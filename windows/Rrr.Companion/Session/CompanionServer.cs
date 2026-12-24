using System.Net;
using System.Security.Cryptography;
using Org.BouncyCastle.Math;
using Rrr.Companion.Injection;
using Rrr.Companion.Protocol;
using System.Net;
using System.Security.Cryptography;
using Rrr.Companion.Security;

namespace Rrr.Companion.Session;

public sealed class CompanionServer : IDisposable
{
    private const int WatchdogMs = 250;
    private const int NegotiationTimeoutMs = 30_000;
    private const int TagErrorLimit = 3;
    private const int MaxPairingAttempts = 3;
    private const long PairingCodeLifetimeMs = 60_000;

    private readonly object _gate = new();
    private readonly PairingStore _pairingStore;
    private readonly IInputInjector _injector;
    private readonly Action<byte[], IPEndPoint> _send;
    private readonly Func<long> _clockMs;
    private readonly Dictionary<uint, Session> _sessions = new();
    private readonly Dictionary<IPEndPoint, uint> _helloByRemote = new();
    private readonly object _randomLock = new();

    private string? _pairingCode;
    private long _pairingCodeExpiresAt;
    private int _pairingFailedAttempts;
    private bool _disposed;

    public CompanionServer(
        PairingStore pairingStore,
        IInputInjector injector,
        Action<byte[], IPEndPoint> send,
        Func<long>? clockMs = null)
    {
        _pairingStore = pairingStore ?? throw new ArgumentNullException(nameof(pairingStore));
        _injector = injector ?? throw new ArgumentNullException(nameof(injector));
        _send = send ?? throw new ArgumentNullException(nameof(send));
        _clockMs = clockMs ?? (() => Environment.TickCount64);
    }

    public string? PairingCode => _pairingCode;

    public void BeginPairing()
    {
        lock (_gate)
        {
            _pairingCode = GenerateCode();
            _pairingCodeExpiresAt = _clockMs() + PairingCodeLifetimeMs;
            _pairingFailedAttempts = 0;
        }
    }

    internal string BeginPairing(string code)
    {
        if (code.Length != 6 || !code.All(char.IsDigit))
        {
            throw new RrrProtocolException("invalid pairing code");
        }

        lock (_gate)
        {
            _pairingCode = code;
            _pairingCodeExpiresAt = _clockMs() + PairingCodeLifetimeMs;
            _pairingFailedAttempts = 0;
            return code;
        }
    }

    public void ProcessDatagram(byte[] datagram, IPEndPoint remote)
    {
        if (datagram is null || remote is null || _disposed)
        {
            return;
        }

        try
        {
            ProcessDatagramCore(datagram, remote);
        }
        catch (RrrProtocolException)
        {
            // Silent rejection, no injection and no secret in logs.
        }
        catch (Exception)
        {
            // Avoid killing the receive loop.
        }
    }

    private void ProcessDatagramCore(byte[] datagram, IPEndPoint remote)
    {
        (RrrMessageType type, uint sessionId, ulong sequence, byte[] payload) = RrrFrame.Parse(datagram);

        if (type == RrrMessageType.Hello)
        {
            ProcessHello(datagram, payload, remote);
            return;
        }

        if (type == RrrMessageType.Pair)
        {
            if (sessionId == 0)
            {
                throw new RrrProtocolException("invalid session id");
            }

            Session pairingSession = GetSession(sessionId);
            ProcessPair(pairingSession, datagram, payload, sequence);
            return;
        }

        if (sessionId == 0 || !_sessions.TryGetValue(sessionId, out Session? session))
        {
            throw new RrrProtocolException("unknown session");
        }

        if (session.Cipher is null)
        {
            throw new RrrProtocolException("session is not ready");
        }

        if (type is RrrMessageType.Open or RrrMessageType.State or RrrMessageType.Ping or RrrMessageType.Close)
        {
            ProcessProtected(session, datagram, type, sequence);
        }
        else
        {
            throw new RrrProtocolException("unexpected message type");
        }
    }

    public void Tick()
    {
        long now = _clockMs();
        List<uint> expired = new();
        lock (_gate)
        {
            foreach (KeyValuePair<uint, Session> entry in _sessions)
            {
                Session session = entry.Value;
                if (session.Cipher is null)
                {
                    if (now - session.CreatedMs >= NegotiationTimeoutMs)
                    {
                        expired.Add(entry.Key);
                    }
                }
                else if (now - session.LastActivityMs >= WatchdogMs)
                {
                    expired.Add(entry.Key);
                }
            }
        }

        foreach (uint id in expired)
        {
            DestroySession(id, releaseInputs: true);
        }
    }

    public void Dispose()
    {
        if (_disposed)
        {
            return;
        }

        _disposed = true;
        lock (_gate)
        {
            foreach (uint id in _sessions.Keys.ToArray())
            {
                DestroySessionUnsafe(id, releaseInputs: true);
            }
        }

        _injector.Dispose();
    }

    private void ProcessHello(byte[] frame, byte[] payload, IPEndPoint remote)
    {
        if (payload.Length != 1 + 1 + 16 + 16)
        {
            throw new RrrProtocolException("invalid HELLO payload");
        }

        if (payload[0] != 0x01 || payload[1] != 0x01)
        {
            SendError(0, remote, 0x0001, frame);
            return;
        }

        byte[] handle = payload.AsSpan(2, 16).ToArray();
        byte[] clientNonce = payload.AsSpan(18, 16).ToArray();

        lock (_gate)
        {
            if (_helloByRemote.TryGetValue(remote, out uint existingId)
                && _sessions.TryGetValue(existingId, out Session? existing)
                && existing.HelloFrame is not null
                && existing.HelloFrame.AsSpan().SequenceEqual(frame))
            {
                _send(existing.HelloAckFrame!, remote);
                return;
            }

            uint sessionId = AllocateSessionId();
            byte[] serverNonce = new byte[16];
            RandomNumberGenerator.Fill(serverNonce);
            byte[] helloAckPayload = new byte[1 + 1 + 16];
            helloAckPayload[0] = 0x01;
            helloAckPayload[1] = _pairingStore.Contains(handle) ? (byte)0x01 : (byte)0x00;
            Buffer.BlockCopy(serverNonce, 0, helloAckPayload, 2, 16);
            byte[] helloAck = RrrFrame.Create(RrrMessageType.HelloAck, sessionId, 0, helloAckPayload);

            var session = new Session
            {
                Id = sessionId,
                Remote = remote,
                Handle = handle,
                HelloFrame = (byte[])frame.Clone(),
                HelloAckFrame = helloAck,
                CreatedMs = _clockMs(),
                LastActivityMs = _clockMs(),
                KnownPairing = _pairingStore.Contains(handle),
            };

            _sessions[sessionId] = session;
            _helloByRemote[remote] = sessionId;
            _send(helloAck, remote);
        }
    }

    private void ProcessPair(Session session, byte[] frame, byte[] payload, ulong sequence)
    {
        if (payload.Length < 1)
        {
            throw new RrrProtocolException("invalid PAIR payload");
        }

        byte stage = payload[0];

        lock (_gate)
        {
            if (session.LastPairFrame is not null
                && session.LastPairFrame.AsSpan().SequenceEqual(frame))
            {
                if (session.LastPairResponse is not null)
                {
                    _send(session.LastPairResponse, session.Remote);
                }

                return;
            }

            if (session.Cipher is not null)
            {
                throw new RrrProtocolException("pairing already completed");
            }

            if (session.Pairing is null)
            {
                string password;
                if (session.KnownPairing)
                {
                    if (!_pairingStore.TryLoad(session.Handle, out byte[] secret))
                    {
                        throw new RrrProtocolException("unknown pairing");
                    }

                    password = JpakeParticipant.FormatPairingPassword(secret);
                    CryptographicOperations.ZeroMemory(secret);
                }
                else
                {
                    long now = _clockMs();
                    if (_pairingCode is null || now > _pairingCodeExpiresAt
                        || _pairingFailedAttempts >= MaxPairingAttempts)
                    {
                        throw new RrrProtocolException("pairing unavailable");
                    }

                    password = _pairingCode;
                }

                session.Pairing = new JpakeParticipant(
                    JpakeRole.Pc,
                    session.Id,
                    session.HelloFrame!,
                    session.HelloAckFrame!,
                    password);
            }

            byte[]? response = null;
            try
            {
                switch (stage)
                {
                    case 0x01:
                        response = session.Pairing.ProcessStage01AndCreateStage02(frame);
                        break;
                    case 0x03:
                        session.Pairing.ProcessStage03(frame);
                        response = null;
                        break;
                    case 0x04:
                        response = session.Pairing.VerifyStage04AndCreateStage05(frame);
                        JpakeSessionKeys keys = session.Pairing.SessionKeys;

                        if (!session.KnownPairing)
                        {
                            _pairingStore.Save(session.Handle, keys.PairingMaster);
                            _pairingCode = null;
                            _pairingFailedAttempts = 0;
                        }

                        session.Cipher = RrrSessionCipher.FromPrk(keys.Prk, session.Id, SessionRole.Pc);
                        session.Pairing = null;
                        break;
                    default:
                        throw new RrrProtocolException("invalid PAIR stage");
                }
            }
            catch (RrrProtocolException)
            {
                if (!session.KnownPairing)
                {
                    _pairingFailedAttempts++;
                }

                session.Pairing = null;
                SendUnencryptedError(session.Id, session.Remote, 0x0004);
                DestroySessionUnsafe(session.Id, releaseInputs: true);
                _sessions.Remove(session.Id);
                _helloByRemote.Remove(session.Remote);
                throw;
            }

            session.LastPairFrame = (byte[])frame.Clone();
            session.LastPairResponse = response is null ? null : (byte[])response.Clone();
            session.LastActivityMs = _clockMs();

            if (response is not null)
            {
                _send(response, session.Remote);
            }
        }
    }

    private void ProcessProtected(Session session, byte[] frame, RrrMessageType type, ulong sequence)
    {
        lock (_gate)
        {
            try
            {
                if (type == RrrMessageType.Open)
                {
                    if (session.LastOpenFrame is not null
                        && session.LastOpenFrame.AsSpan().SequenceEqual(frame))
                    {
                        if (session.LastOpenResponse is not null)
                        {
                            _send(session.LastOpenResponse, session.Remote);
                        }

                        session.LastActivityMs = _clockMs();
                        return;
                    }

                    byte[]? plaintext = session.Cipher!.OpenIfFresh(frame);
                    if (plaintext is null)
                    {
                        return;
                    }

                    if (plaintext.Length != 1 || !DeviceKinds.TryFromWire(plaintext[0], out DeviceKind device))
                    {
                        SendEncryptedError(session, 0x0003);
                        DestroySessionUnsafe(session.Id, releaseInputs: true);
                        return;
                    }

                    uint? otherOpen = _sessions.Values
                        .Where(s => s.Id != session.Id && s.Device is not null)
                        .Select(s => (uint?)s.Id)
                        .FirstOrDefault();
                    if (otherOpen.HasValue)
                    {
                        DestroySessionUnsafe(otherOpen.Value, releaseInputs: true);
                    }

                    try
                    {
                        _injector.Open(device);
                    }
                    catch (RrrProtocolException)
                    {
                        SendEncryptedError(session, 0x0006);
                        DestroySessionUnsafe(session.Id, releaseInputs: true);
                        return;
                    }
                    catch (Exception)
                    {
                        SendEncryptedError(session, 0x0007);
                        DestroySessionUnsafe(session.Id, releaseInputs: true);
                        return;
                    }

                    session.Device = device;
                    byte[] ready = session.Cipher.Seal(RrrMessageType.Ready, Array.Empty<byte>());
                    session.LastOpenFrame = (byte[])frame.Clone();
                    session.LastOpenResponse = ready;
                    session.LastActivityMs = _clockMs();
                    _send(ready, session.Remote);
                    return;
                }

                if (type == RrrMessageType.State)
                {
                    if (session.Device is null)
                    {
                        SendEncryptedError(session, 0x0008);
                        DestroySessionUnsafe(session.Id, releaseInputs: true);
                        return;
                    }

                    byte[]? plaintext = session.Cipher.OpenIfFresh(frame);
                    if (plaintext is null)
                    {
                        return;
                    }

                    InputState state;
                    try
                    {
                        state = RrrStateCodec.Decode(session.Device.Value, plaintext);
                    }
                    catch (RrrProtocolException)
                    {
                        SendEncryptedError(session, 0x0002);
                        DestroySessionUnsafe(session.Id, releaseInputs: true);
                        return;
                    }

                    try
                    {
                        _injector.Apply(session.Device.Value, state);
                    }
                    catch (RrrProtocolException)
                    {
                        SendEncryptedError(session, 0x0002);
                        DestroySessionUnsafe(session.Id, releaseInputs: true);
                        return;
                    }

                    session.LastActivityMs = _clockMs();
                    return;
                }

                if (type == RrrMessageType.Ping)
                {
                    byte[]? plaintext = session.Cipher.OpenIfFresh(frame);
                    if (plaintext is null)
                    {
                        return;
                    }

                    if (plaintext.Length != 8)
                    {
                        SendEncryptedError(session, 0x0002);
                        DestroySessionUnsafe(session.Id, releaseInputs: true);
                        return;
                    }

                    byte[] pong = session.Cipher.Seal(RrrMessageType.Pong, plaintext);
                    session.LastActivityMs = _clockMs();
                    _send(pong, session.Remote);
                    return;
                }

                if (type == RrrMessageType.Close)
                {
                    byte[]? plaintext = session.Cipher.OpenIfFresh(frame);
                    if (plaintext is null)
                    {
                        return;
                    }

                    if (plaintext.Length != 1 || plaintext[0] > 0x03)
                    {
                        SendEncryptedError(session, 0x0002);
                        DestroySessionUnsafe(session.Id, releaseInputs: true);
                        return;
                    }

                    DestroySessionUnsafe(session.Id, releaseInputs: true);
                    return;
                }
            }
            catch (RrrProtocolException exception)
            {
                if (exception.Message.Contains("authentication failed", StringComparison.OrdinalIgnoreCase))
                {
                    session.TagErrors++;
                    if (session.TagErrors >= TagErrorLimit)
                    {
                        DestroySessionUnsafe(session.Id, releaseInputs: true);
                    }
                }
                else
                {
                    DestroySessionUnsafe(session.Id, releaseInputs: true);
                }

                return;
            }
        }
    }

    private void SendEncryptedError(Session session, ushort code)
    {
        byte[] payload = new byte[2];
        payload[0] = (byte)(code >> 8);
        payload[1] = (byte)(code & 0xFF);
        try
        {
            byte[] frame = session.Cipher!.Seal(RrrMessageType.Error, payload);
            _send(frame, session.Remote);
        }
        catch
        {
        }
    }

    private void SendUnencryptedError(uint sessionId, IPEndPoint remote, ushort code)
    {
        byte[] payload = new byte[2];
        payload[0] = (byte)(code >> 8);
        payload[1] = (byte)(code & 0xFF);
        byte[] frame = RrrFrame.Create(RrrMessageType.Error, sessionId, 0, payload);
        _send(frame, remote);
    }

    private void SendError(uint sessionId, IPEndPoint remote, ushort code, byte[]? originalFrame)
    {
        SendUnencryptedError(sessionId, remote, code);
    }

    private uint AllocateSessionId()
    {
        while (true)
        {
            byte[] bytes = new byte[4];
            RandomNumberGenerator.Fill(bytes);
            uint value = BitConverter.ToUInt32(bytes, 0);
            if (value != 0 && !_sessions.ContainsKey(value))
            {
                return value;
            }
        }
    }

    private Session GetSession(uint sessionId)
    {
        if (!_sessions.TryGetValue(sessionId, out Session? session))
        {
            throw new RrrProtocolException("unknown session");
        }

        return session;
    }

    private void DestroySession(uint id, bool releaseInputs)
    {
        lock (_gate)
        {
            DestroySessionUnsafe(id, releaseInputs);
        }
    }

    private void DestroySessionUnsafe(uint id, bool releaseInputs)
    {
        if (!_sessions.TryGetValue(id, out Session? session))
        {
            return;
        }

        _sessions.Remove(id);
        _helloByRemote.Remove(session.Remote);

        try
        {
            session.Cipher?.Dispose();
        }
        catch
        {
        }

        if (releaseInputs && session.Device is not null)
        {
            try
            {
                _injector.Close();
            }
            catch
            {
            }
        }
    }

    private string GenerateCode()
    {
        lock (_randomLock)
        {
            uint value;
            do
            {
                byte[] bytes = new byte[4];
                RandomNumberGenerator.Fill(bytes);
                value = BitConverter.ToUInt32(bytes, 0);
            }
            while (value >= uint.MaxValue - (uint.MaxValue % 1_000_000));

            return (value % 1_000_000).ToString("D6");
        }
    }

    private sealed class Session
    {
        public uint Id;
        public IPEndPoint Remote = new(IPAddress.Loopback, 0);
        public byte[] Handle = Array.Empty<byte>();
        public bool KnownPairing;
        public byte[]? HelloFrame;
        public byte[]? HelloAckFrame;
        public JpakeParticipant? Pairing;
        public byte[]? LastPairFrame;
        public byte[]? LastPairResponse;
        public byte[]? LastOpenFrame;
        public byte[]? LastOpenResponse;
        public RrrSessionCipher? Cipher;
        public DeviceKind? Device;
        public int TagErrors;
        public long CreatedMs;
        public long LastActivityMs;
    }
}
