using System.Buffers.Binary;
using System.ComponentModel;
using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Runtime.Versioning;
using System.Security.Cryptography;

using Rrr.Companion.Input;
using Rrr.Companion.Protocol;
using Rrr.Companion.Security;

namespace Rrr.Companion;

[SupportedOSPlatform("windows")]
internal sealed class UdpCompanionServer : IAsyncDisposable
{
    private const int DefaultPort = 45800;
    private const int MaximumSessions = 16;
    private const int AuthenticationFailureLimit = 3;
    // Reserve the 50 ms receive-loop poll interval within the 250 ms release limit.
    private static readonly TimeSpan WatchdogTimeout = TimeSpan.FromMilliseconds(200);
    private static readonly TimeSpan HandshakeTimeout = TimeSpan.FromSeconds(60);
    private static readonly TimeSpan OpenHandshakeTimeout = TimeSpan.FromSeconds(10);

    private readonly UdpClient _udp;
    private readonly PairingStore _pairings;
    private readonly PairingCodeManager _pairingCodes;
    private readonly Func<IRrrInputInjector> _inputInjectorFactory;
    private readonly Func<IRrrGamepadInjector> _gamepadInjectorFactory;
    private readonly byte[]? _companionId;
    private readonly ulong? _bluetoothAddress;
    private readonly SemaphoreSlim _processing = new(1, 1);
    private readonly Dictionary<uint, Session> _sessions = [];

    public UdpCompanionServer(
        int port = DefaultPort,
        PairingStore? pairings = null,
        PairingCodeManager? pairingCodes = null,
        Func<IRrrInputInjector>? inputInjectorFactory = null,
        Func<IRrrGamepadInjector>? gamepadInjectorFactory = null,
        byte[]? companionId = null,
        ulong? bluetoothAddress = null)
    {
        _udp = new UdpClient(new IPEndPoint(IPAddress.Any, port));
        _pairings = pairings ?? new PairingStore();
        _pairingCodes = pairingCodes ?? new PairingCodeManager();
        _inputInjectorFactory = inputInjectorFactory ?? (() => new WindowsInputInjector());
        _gamepadInjectorFactory = gamepadInjectorFactory ?? (() => new ViiperGamepadInjector());
        if (companionId is not null && companionId.Length != 16)
        {
            throw new ArgumentException("Companion ID must be 16 bytes", nameof(companionId));
        }

        _companionId = companionId is null ? null : (byte[])companionId.Clone();
        _bluetoothAddress = bluetoothAddress;
    }

    public int LocalPort => ((IPEndPoint)_udp.Client.LocalEndPoint!).Port;

    public async Task RunAsync(CancellationToken cancellationToken)
    {
        Console.WriteLine($"RRR écoute sur UDP :{((IPEndPoint)_udp.Client.LocalEndPoint!).Port}");
        try
        {
            while (!cancellationToken.IsCancellationRequested)
            {
                using CancellationTokenSource receiveTimeout =
                    CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
                receiveTimeout.CancelAfter(TimeSpan.FromMilliseconds(50));

                UdpReceiveResult datagram;
                try
                {
                    datagram = await _udp.ReceiveAsync(receiveTimeout.Token);
                }
                catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
                {
                    await ExpireSessionsAsync(cancellationToken);
                    continue;
                }

                try
                {
                    IPEndPoint remote = datagram.RemoteEndPoint;
                    CompanionPeer peer = new(
                        remote,
                        async (frame, token) => _ = await _udp.SendAsync(frame, remote, token));
                    await ProcessDatagramAsync(datagram.Buffer, peer, cancellationToken);
                }
                catch (RrrProtocolException)
                {
                    Console.WriteLine("Trame RRR rejetée.");
                }
                catch (CryptographicException)
                {
                    Console.WriteLine("Échec d'authentification RRR.");
                }
            }

        }
        finally
        {
            await _processing.WaitAsync(CancellationToken.None);
            try
            {
                foreach (Session session in _sessions.Values)
                {
                    DisposeSession(session);
                }

                _sessions.Clear();
            }
            finally
            {
                _processing.Release();
            }
        }
    }

    public ValueTask DisposeAsync()
    {
        _udp.Dispose();
        return ValueTask.CompletedTask;
    }

    internal async Task ProcessStreamFrameAsync(
        byte[] datagram,
        CompanionPeer peer,
        CancellationToken cancellationToken) =>
        await ProcessDatagramAsync(datagram, peer, cancellationToken);

    internal async Task ClosePeerAsync(CompanionPeer peer, CancellationToken cancellationToken)
    {
        await _processing.WaitAsync(cancellationToken);
        try
        {
            foreach (Session session in _sessions.Values.Where(session => session.Peer.IsSamePeer(peer)).ToArray())
            {
                RemoveSession(session);
            }
        }
        finally
        {
            _processing.Release();
        }
    }

    private async Task ProcessDatagramAsync(
        byte[] datagram,
        CompanionPeer peer,
        CancellationToken cancellationToken)
    {
        await _processing.WaitAsync(cancellationToken);
        try
        {
            ExpireSessions();
            RrrPacket packet = RrrFrame.Decode(datagram);
            if (RrrDiscoveryCodec.IsRequest(packet))
            {
                if (_companionId is not null)
                {
                    byte[] response = RrrDiscoveryCodec.CreateResponse(
                        _companionId,
                        Environment.MachineName,
                        _bluetoothAddress);
                    await peer.SendAsync(response, cancellationToken);
                }

                return;
            }

            if (packet.Type == RrrMessageType.Hello)
            {
                await HandleHelloAsync(datagram, packet, peer, cancellationToken);
                return;
            }

            if (!_sessions.TryGetValue(packet.SessionId, out Session? session) ||
                !session.Peer.IsSamePeer(peer))
            {
                return;
            }

            if (packet.Type == RrrMessageType.Pair)
            {
                await HandlePairAsync(datagram, packet, session, cancellationToken);
                return;
            }

            if (session.Cipher is not null)
            {
                await HandleProtectedAsync(datagram, session, cancellationToken);
            }
        }
        finally
        {
            _processing.Release();
        }
    }

    private async Task HandleHelloAsync(
        byte[] encodedHello,
        RrrPacket packet,
        CompanionPeer peer,
        CancellationToken cancellationToken)
    {
        if (packet.SessionId != 0 ||
            packet.Sequence != 0 ||
            packet.Payload.Length != 34 ||
            packet.Payload[0] != 1 ||
            packet.Payload[1] != 1)
        {
            throw new RrrProtocolException("invalid HELLO");
        }

        Session? retransmission = _sessions.Values.FirstOrDefault(session =>
            session.Peer.IsSamePeer(peer) &&
            session.HelloFrame.AsSpan().SequenceEqual(encodedHello));
        if (retransmission is not null)
        {
            await SendAsync(retransmission.HelloAckFrame, peer, cancellationToken);
            return;
        }

        if (_sessions.Count >= MaximumSessions)
        {
            return;
        }

        byte[] pairingId = packet.Payload.AsSpan(2, 16).ToArray();
        byte[]? storedSecret = _pairings.Load(pairingId);
        bool pairingKnown = storedSecret is not null;
        string? pairingCode = null;
        string password;
        if (storedSecret is not null)
        {
            password = Convert.ToHexString(storedSecret).ToLowerInvariant();
            CryptographicOperations.ZeroMemory(storedSecret);
        }
        else
        {
            pairingCode = _pairingCodes.GetActiveCode();
            password = pairingCode;
        }

        uint sessionId = CreateSessionId();
        byte[] ackPayload = new byte[18];
        ackPayload[0] = 1;
        ackPayload[1] = pairingKnown ? (byte)1 : (byte)0;
        RandomNumberGenerator.Fill(ackPayload.AsSpan(2));
        byte[] helloAck = RrrFrame.Create(RrrMessageType.HelloAck, sessionId, 0, ackPayload);
        JpakeParticipant participant = new(
            JpakeRole.Pc,
            sessionId,
            encodedHello,
            helloAck,
            password);
        Session session = new(
            sessionId,
            peer,
            pairingId,
            encodedHello,
            helloAck,
            participant,
            pairingCode);
        _sessions.Add(sessionId, session);
        await SendAsync(helloAck, peer, cancellationToken);
    }

    private async Task HandlePairAsync(
        byte[] encodedPair,
        RrrPacket packet,
        Session session,
        CancellationToken cancellationToken)
    {
        if (session.LastPairFrame is not null &&
            session.LastPairFrame.AsSpan().SequenceEqual(encodedPair))
        {
            if (session.LastPairResponse is not null)
            {
                await SendAsync(session.LastPairResponse, session.Peer, cancellationToken);
            }

            return;
        }

        if (session.Cipher is not null)
        {
            return;
        }

        if (session.PairingCode is not null && !_pairingCodes.IsActive(session.PairingCode))
        {
            await RejectHandshakeAsync(session, cancellationToken);
            return;
        }

        try
        {
            byte stage = packet.Payload.FirstOrDefault();
            switch (stage)
            {
                case 0x01:
                    session.LastPairResponse =
                        session.Participant!.ProcessStage01AndCreateStage02(encodedPair);
                    session.LastPairFrame = (byte[])encodedPair.Clone();
                    await SendAsync(session.LastPairResponse, session.Peer, cancellationToken);
                    break;

                case 0x03:
                    session.Participant!.ProcessStage03(encodedPair);
                    session.LastPairFrame = (byte[])encodedPair.Clone();
                    session.LastPairResponse = null;
                    break;

                case 0x04:
                    byte[] stage05 = session.Participant!.VerifyStage04AndCreateStage05(encodedPair);
                    JpakeSessionKeys keys = session.Participant.SessionKeys;
                    byte[] prk = (byte[])keys.Prk.Clone();
                    try
                    {
                        if (session.PairingCode is not null)
                        {
                            _pairings.Save(session.PairingId, keys.PairingMaster);
                            _pairingCodes.Consume(session.PairingCode);
                            session.PairingCode = null;
                        }

                        session.Cipher = RrrSessionCipher.FromPrk(
                            session.SessionId,
                            RrrSessionRole.Pc,
                            prk);
                    }
                    finally
                    {
                        CryptographicOperations.ZeroMemory(prk);
                        session.Participant!.Dispose();
                        session.Participant = null;
                    }

                    session.LastPairFrame = (byte[])encodedPair.Clone();
                    session.LastPairResponse = stage05;
                    session.LastValidAt = Stopwatch.GetTimestamp();
                    await SendAsync(stage05, session.Peer, cancellationToken);
                    break;

                default:
                    throw new RrrProtocolException("unexpected PAIR stage");
            }
        }
        catch (RrrProtocolException)
        {
            _pairingCodes.RecordFailure(session.PairingCode);
            await RejectHandshakeAsync(session, cancellationToken);
        }
    }

    private async Task HandleProtectedAsync(
        byte[] datagram,
        Session session,
        CancellationToken cancellationToken)
    {
        RrrPacket packet;
        byte[]? plaintext;
        try
        {
            bool isFresh = session.Cipher!.TryOpen(datagram, out RrrPacket? decoded, out plaintext);
            packet = decoded!;
            if (!isFresh)
            {
                if (packet.Type == RrrMessageType.Open &&
                    session.LastOpenFrame is not null &&
                    session.LastOpenFrame.AsSpan().SequenceEqual(datagram) &&
                    session.LastOpenResponse is not null)
                {
                    await SendAsync(session.LastOpenResponse, session.Peer, cancellationToken);
                }

                return;
            }

        }
        catch (CryptographicException)
        {
            session.AuthenticationFailures++;
            if (session.AuthenticationFailures >= AuthenticationFailureLimit)
            {
                RemoveSession(session);
            }

            return;
        }

        try
        {
            switch (packet.Type)
            {
                case RrrMessageType.Open:
                    byte[]? openResponse = await OpenDeviceAsync(session, plaintext!, cancellationToken);
                    if (openResponse is not null)
                    {
                        session.LastOpenFrame = (byte[])datagram.Clone();
                        session.LastOpenResponse = openResponse;
                    }

                    break;

                case RrrMessageType.State:
                    ApplyState(session, plaintext!);
                    break;

                case RrrMessageType.Ping:
                    if (plaintext!.Length != 8)
                    {
                        throw new RrrProtocolException("invalid PING");
                    }

                    await SendProtectedAsync(session, RrrMessageType.Pong, plaintext, cancellationToken);
                    break;

                case RrrMessageType.Close:
                    if (plaintext!.Length != 1)
                    {
                        throw new RrrProtocolException("invalid CLOSE");
                    }

                    RemoveSession(session);
                    return;

                default:
                    throw new RrrProtocolException("unexpected protected message");
            }

            session.LastValidAt = Stopwatch.GetTimestamp();
        }
        catch (RrrProtocolException)
        {
            Console.WriteLine("Message de session rejeté.");
        }
        catch (Win32Exception)
        {
            await SendErrorAsync(session, 0x0007, cancellationToken);
            RemoveSession(session);
        }
        catch (GamepadBackendUnavailableException)
        {
            await SendErrorAsync(session, 0x0006, cancellationToken);
            RemoveSession(session);
        }
        finally
        {
            if (plaintext is not null)
            {
                CryptographicOperations.ZeroMemory(plaintext);
            }
        }
    }

    private async Task<byte[]?> OpenDeviceAsync(
        Session session,
        byte[] payload,
        CancellationToken cancellationToken)
    {
        if (payload.Length != 1)
        {
            throw new RrrProtocolException("invalid OPEN");
        }

        RrrDeviceType requested = (RrrDeviceType)payload[0];
        bool isGamepad = requested is RrrDeviceType.Xbox or RrrDeviceType.Ps4 or RrrDeviceType.Ps5;
        if (requested is not (RrrDeviceType.Keyboard or RrrDeviceType.Mouse or RrrDeviceType.Desktop) && !isGamepad)
        {
            await SendErrorAsync(session, 0x0003, cancellationToken);
            return null;
        }

        // A phone that lost the link and reconnects opens a new session while the old one still
        // waits for its expiry timeout. Once the watchdog has released its inputs it is idle:
        // drop it so the reconnect is not rejected as busy.
        foreach (Session stale in _sessions.Values.Where(other =>
            other != session && other.HasActiveInput && !other.ApplicationActive).ToArray())
        {
            RemoveSession(stale);
        }

        if (_sessions.Values.Any(other => other != session && other.HasActiveInput))
        {
            await SendErrorAsync(session, 0x0008, cancellationToken);
            return null;
        }

        session.Injector?.ReleaseAll();
        session.Injector = null;
        session.GamepadInjector?.Dispose();
        session.GamepadInjector = null;
        if (isGamepad)
        {
            try
            {
                session.GamepadInjector = _gamepadInjectorFactory();
            }
            catch (GamepadBackendUnavailableException)
            {
                await SendErrorAsync(session, 0x0006, cancellationToken);
                return null;
            }
        }
        else
        {
            session.Injector = _inputInjectorFactory();
        }

        session.Device = requested;
        session.ApplicationActive = false;
        return await SendProtectedAsync(session, RrrMessageType.Ready, [], cancellationToken);
    }

    private static void ApplyState(Session session, byte[] payload)
    {
        if (session.Device is null)
        {
            throw new RrrProtocolException("STATE received before OPEN");
        }

        RrrInputState state = RrrStateCodec.Decode(session.Device.Value, payload);
        switch (state)
        {
            case RrrKeyboardState keyboard:
                if (session.Injector is null)
                {
                    throw new RrrProtocolException("keyboard STATE received without an injector");
                }

                session.Injector.Apply(keyboard);
                session.ApplicationActive = true;
                break;
            case RrrMouseState mouse:
                if (session.Injector is null)
                {
                    throw new RrrProtocolException("mouse STATE received without an injector");
                }

                session.Injector.Apply(mouse);
                session.ApplicationActive = true;
                break;
            case RrrGamepadState gamepad:
                if (session.GamepadInjector is null)
                {
                    throw new RrrProtocolException("gamepad STATE received without an injector");
                }

                session.GamepadInjector.Apply(gamepad);
                session.ApplicationActive = true;
                break;
            default:
                throw new RrrProtocolException("unsupported input state");
        }
    }

    private async Task SendErrorAsync(Session session, ushort code, CancellationToken cancellationToken)
    {
        byte[] payload = new byte[2];
        BinaryPrimitives.WriteUInt16BigEndian(payload, code);
        await SendProtectedAsync(session, RrrMessageType.Error, payload, cancellationToken);
    }

    private async Task<byte[]> SendProtectedAsync(
        Session session,
        RrrMessageType type,
        byte[] plaintext,
        CancellationToken cancellationToken)
    {
        byte[] frame = session.Cipher!.Seal(type, plaintext);
        await SendAsync(frame, session.Peer, cancellationToken);
        return frame;
    }

    private async Task RejectHandshakeAsync(Session session, CancellationToken cancellationToken)
    {
        await SendAsync(RrrFrame.Create(RrrMessageType.Error, 0, 0, [0x00, 0x05]), session.Peer, cancellationToken);
        RemoveSession(session);
    }

    private static Task SendAsync(byte[] frame, CompanionPeer peer, CancellationToken cancellationToken) =>
        peer.SendAsync(frame, cancellationToken);

    private async Task ExpireSessionsAsync(CancellationToken cancellationToken)
    {
        await _processing.WaitAsync(cancellationToken);
        try
        {
            ExpireSessions();
        }
        finally
        {
            _processing.Release();
        }
    }

    private void ExpireSessions()
    {
        long now = Stopwatch.GetTimestamp();
        foreach (Session session in _sessions.Values.ToArray())
        {
            TimeSpan age = Stopwatch.GetElapsedTime(session.LastValidAt == 0 ? session.CreatedAt : session.LastValidAt, now);
            TimeSpan timeout = session.Cipher is null ? HandshakeTimeout : OpenHandshakeTimeout;
            if (age >= timeout)
            {
                RemoveSession(session);
            }
            else if (session.ApplicationActive && age >= WatchdogTimeout)
            {
                try
                {
                    session.Injector?.ReleaseAll();
                    session.GamepadInjector?.ReleaseAll();
                    session.ApplicationActive = false;
                }
                catch (Exception exception) when (exception is Win32Exception or IOException)
                {
                    Console.WriteLine("Windows n'a pas confirmé la libération des entrées.");
                    RemoveSession(session);
                }
            }
        }
    }

    private void RemoveSession(Session session)
    {
        if (_sessions.Remove(session.SessionId))
        {
            DisposeSession(session);
        }
    }

    private static void DisposeSession(Session session)
    {
        try
        {
            session.Dispose();
        }
        catch (Exception exception) when (exception is Win32Exception or IOException)
        {
            Console.WriteLine("Windows n'a pas confirmé la libération de toutes les entrées.");
        }
    }

    private uint CreateSessionId()
    {
        Span<byte> bytes = stackalloc byte[sizeof(uint)];
        uint sessionId;
        do
        {
            RandomNumberGenerator.Fill(bytes);
            sessionId = BinaryPrimitives.ReadUInt32BigEndian(bytes);
        } while (sessionId == 0 || _sessions.ContainsKey(sessionId));

        return sessionId;
    }

    private sealed class Session(
        uint sessionId,
        CompanionPeer peer,
        byte[] pairingId,
        byte[] helloFrame,
        byte[] helloAckFrame,
        JpakeParticipant participant,
        string? pairingCode) : IDisposable
    {
        public uint SessionId { get; } = sessionId;
        public CompanionPeer Peer { get; } = peer;
        public byte[] PairingId { get; } = pairingId;
        public byte[] HelloFrame { get; } = helloFrame;
        public byte[] HelloAckFrame { get; } = helloAckFrame;
        public JpakeParticipant? Participant { get; set; } = participant;
        public string? PairingCode { get; set; } = pairingCode;
        public byte[]? LastPairFrame { get; set; }
        public byte[]? LastPairResponse { get; set; }
        public byte[]? LastOpenFrame { get; set; }
        public byte[]? LastOpenResponse { get; set; }
        public RrrSessionCipher? Cipher { get; set; }
        public IRrrInputInjector? Injector { get; set; }
        public IRrrGamepadInjector? GamepadInjector { get; set; }
        public RrrDeviceType? Device { get; set; }
        public bool HasActiveInput => Injector is not null || GamepadInjector is not null;
        public bool ApplicationActive { get; set; }
        public int AuthenticationFailures { get; set; }
        public long CreatedAt { get; } = Stopwatch.GetTimestamp();
        public long LastValidAt { get; set; }

        public void Dispose()
        {
            try
            {
                Injector?.ReleaseAll();
            }
            finally
            {
                try
                {
                    GamepadInjector?.Dispose();
                }
                finally
                {
                    Cipher?.Dispose();
                    Participant?.Dispose();
                    CryptographicOperations.ZeroMemory(PairingId);
                }
            }
        }
    }
}

internal sealed class CompanionPeer(
    object identity,
    Func<byte[], CancellationToken, Task> sendAsync)
{
    private readonly object _identity = identity;
    private readonly Func<byte[], CancellationToken, Task> _sendAsync = sendAsync;

    public bool IsSamePeer(CompanionPeer other) => Equals(_identity, other._identity);

    public Task SendAsync(byte[] frame, CancellationToken cancellationToken) =>
        _sendAsync(frame, cancellationToken);
}
