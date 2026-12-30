using System.Buffers.Binary;
using System.Security.Cryptography;

using Rrr.Companion.Protocol;

namespace Rrr.Companion.Security;

public enum RrrSessionRole
{
    Phone,
    Pc,
}

public sealed class RrrSessionCipher : IDisposable
{
    private const int KeyLength = 32;
    private const int NonceLength = 12;
    private const int TagLength = 16;
    private static readonly HashSet<RrrMessageType> PhoneToPcTypes =
    [
        RrrMessageType.Open,
        RrrMessageType.State,
        RrrMessageType.Ping,
    ];
    private static readonly HashSet<RrrMessageType> PcToPhoneTypes =
    [
        RrrMessageType.Ready,
        RrrMessageType.Pong,
        RrrMessageType.Error,
    ];

    private readonly RrrSessionRole _role;
    private readonly byte[] _phoneToPcKey;
    private readonly byte[] _pcToPhoneKey;
    private readonly byte[] _audioKey;
    private readonly byte[] _micKey;
    private ulong _nextOutboundSequence;
    private ulong? _lastInboundSequence;
    private bool _outboundExhausted;
    private bool _disposed;

    private RrrSessionCipher(uint sessionId, RrrSessionRole role, byte[] prk)
    {
        if (sessionId == 0)
        {
            throw new RrrProtocolException("encrypted session id must be non-zero");
        }

        if (prk.Length != KeyLength)
        {
            throw new RrrProtocolException("invalid session PRK length");
        }

        if (!Enum.IsDefined(role))
        {
            throw new RrrProtocolException("invalid session role");
        }

        SessionId = sessionId;
        _role = role;
        _phoneToPcKey = CryptoPrimitives.HkdfExpand(prk, "RRR/v1/aes-256-gcm/phone-to-pc", KeyLength);
        _pcToPhoneKey = CryptoPrimitives.HkdfExpand(prk, "RRR/v1/aes-256-gcm/pc-to-phone", KeyLength);
        _audioKey = CryptoPrimitives.HkdfExpand(prk, "RRR/v2/aes-256-gcm/game-audio", KeyLength);
        _micKey = CryptoPrimitives.HkdfExpand(prk, "RRR/v2/aes-256-gcm/mic-audio", KeyLength);
    }

    public byte[] CopyAudioKey()
    {
        ThrowIfDisposed();
        return (byte[])_audioKey.Clone();
    }

    public byte[] CopyMicKey()
    {
        ThrowIfDisposed();
        return (byte[])_micKey.Clone();
    }

    public uint SessionId { get; }

    public static RrrSessionCipher FromPrk(uint sessionId, RrrSessionRole role, byte[] prk) =>
        new(sessionId, role, prk);

    public byte[] Seal(RrrMessageType type, ReadOnlySpan<byte> plaintext)
    {
        ThrowIfDisposed();
        if (!IsOutboundType(type))
        {
            throw new RrrProtocolException("message type is not allowed in this direction");
        }

        if (plaintext.Length + RrrFrame.HeaderLength + TagLength > RrrFrame.MaxMessageLength)
        {
            throw new RrrProtocolException("protected message exceeds maximum size");
        }

        if (_outboundExhausted)
        {
            throw new RrrProtocolException("outbound sequence exhausted");
        }

        ulong sequence = _nextOutboundSequence;
        byte[] header = RrrFrame.Create(type, SessionId, sequence, ReadOnlySpan<byte>.Empty);
        byte[] ciphertext = new byte[plaintext.Length];
        byte[] tag = new byte[TagLength];
        byte[] nonce = CreateNonce(sequence);
        try
        {
            using (AesGcm aes = new(OutboundKey(), TagLength))
            {
                aes.Encrypt(nonce, plaintext, ciphertext, tag, header);
            }

            byte[] payload = new byte[ciphertext.Length + tag.Length];
            ciphertext.CopyTo(payload, 0);
            tag.CopyTo(payload, ciphertext.Length);
            byte[] result = RrrFrame.Create(type, SessionId, sequence, payload);

            if (sequence == ulong.MaxValue)
            {
                _outboundExhausted = true;
            }
            else
            {
                _nextOutboundSequence++;
            }

            return result;
        }
        finally
        {
            CryptographicOperations.ZeroMemory(nonce);
            CryptographicOperations.ZeroMemory(ciphertext);
            CryptographicOperations.ZeroMemory(tag);
        }
    }

    public bool TryOpen(ReadOnlySpan<byte> encodedFrame, out RrrPacket? packet, out byte[]? plaintext)
    {
        ThrowIfDisposed();
        RrrPacket decoded = RrrFrame.Decode(encodedFrame);
        if (!IsInboundType(decoded.Type))
        {
            throw new RrrProtocolException("message type is not allowed in this direction");
        }

        if (decoded.SessionId != SessionId)
        {
            throw new RrrProtocolException("message belongs to another session");
        }

        if (decoded.Payload.Length < TagLength)
        {
            throw new RrrProtocolException("protected payload is shorter than its tag");
        }

        if (_lastInboundSequence is ulong previous && decoded.Sequence <= previous)
        {
            LastAcceptedGap = 0;
            packet = decoded;
            plaintext = null;
            return false;
        }

        ulong gap = _lastInboundSequence is ulong last ? decoded.Sequence - last - 1 : 0;

        int ciphertextLength = decoded.Payload.Length - TagLength;
        byte[] ciphertext = decoded.Payload.AsSpan(0, ciphertextLength).ToArray();
        byte[] tag = decoded.Payload.AsSpan(ciphertextLength).ToArray();
        byte[] nonce = CreateNonce(decoded.Sequence);
        byte[] header = RrrFrame.Create(decoded.Type, decoded.SessionId, decoded.Sequence, ReadOnlySpan<byte>.Empty);
        byte[] cleartext = new byte[ciphertextLength];
        try
        {
            using AesGcm aes = new(InboundKey(), TagLength);
            aes.Decrypt(nonce, ciphertext, tag, cleartext, header);
        }
        catch (CryptographicException)
        {
            CryptographicOperations.ZeroMemory(cleartext);
            throw;
        }
        finally
        {
            CryptographicOperations.ZeroMemory(ciphertext);
            CryptographicOperations.ZeroMemory(tag);
            CryptographicOperations.ZeroMemory(nonce);
        }

        _lastInboundSequence = decoded.Sequence;
        LastAcceptedGap = gap;
        packet = decoded;
        plaintext = cleartext;
        return true;
    }

    /// <summary>Nombre de numéros de séquence sautés par la dernière trame acceptée (0 si aucune perte).</summary>
    public ulong LastAcceptedGap { get; private set; }

    public void Dispose()
    {
        if (_disposed)
        {
            return;
        }

        CryptographicOperations.ZeroMemory(_phoneToPcKey);
        CryptographicOperations.ZeroMemory(_pcToPhoneKey);
        CryptographicOperations.ZeroMemory(_audioKey);
        CryptographicOperations.ZeroMemory(_micKey);
        _disposed = true;
    }

    private byte[] CreateNonce(ulong sequence)
    {
        byte[] nonce = new byte[NonceLength];
        BinaryPrimitives.WriteUInt32BigEndian(nonce, SessionId);
        BinaryPrimitives.WriteUInt64BigEndian(nonce.AsSpan(sizeof(uint)), sequence);
        return nonce;
    }

    private byte[] OutboundKey() =>
        _role == RrrSessionRole.Pc ? _pcToPhoneKey : _phoneToPcKey;

    private byte[] InboundKey() =>
        _role == RrrSessionRole.Pc ? _phoneToPcKey : _pcToPhoneKey;

    private bool IsOutboundType(RrrMessageType type) =>
        _role == RrrSessionRole.Pc
            ? PcToPhoneTypes.Contains(type) || type == RrrMessageType.Close
            : PhoneToPcTypes.Contains(type) || type == RrrMessageType.Close;

    private bool IsInboundType(RrrMessageType type) =>
        _role == RrrSessionRole.Pc
            ? PhoneToPcTypes.Contains(type) || type == RrrMessageType.Close
            : PcToPhoneTypes.Contains(type) || type == RrrMessageType.Close;

    private void ThrowIfDisposed()
    {
        ObjectDisposedException.ThrowIf(_disposed, this);
    }
}
