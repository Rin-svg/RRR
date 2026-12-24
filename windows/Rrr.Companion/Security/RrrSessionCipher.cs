using System.Buffers.Binary;
using System.Security.Cryptography;
using Org.BouncyCastle.Crypto;
using Org.BouncyCastle.Crypto.Engines;
using Org.BouncyCastle.Crypto.Modes;
using Org.BouncyCastle.Crypto.Parameters;
using Rrr.Companion.Protocol;

namespace Rrr.Companion.Security;

public enum SessionRole
{
    Phone,
    Pc,
}

/// <summary>
/// Chiffre et déchiffre les messages RRR avec AES-256-GCM et applique le contrôle anti-rejeu par séquence.
/// Les clés directionnelles viennent de HKDF-Extract/Expand et les primitives GCM de Bouncy Castle.
/// </summary>
public sealed class RrrSessionCipher : IDisposable
{
    private const int KeySize = 32;
    private const int NonceSize = 12;
    private const int TagSize = 16;
    private const int TagBits = TagSize * 8;

    private static readonly RrrMessageType[] PhoneToPcTypes =
    {
        RrrMessageType.Open,
        RrrMessageType.State,
        RrrMessageType.Ping,
    };

    private static readonly RrrMessageType[] PcToPhoneTypes =
    {
        RrrMessageType.Ready,
        RrrMessageType.Pong,
        RrrMessageType.Error,
    };

    private static readonly RrrMessageType[] BidirectionalTypes =
    {
        RrrMessageType.Close,
    };

    private readonly object _gate = new();
    private readonly uint _sessionId;
    private readonly SessionRole _role;
    private readonly byte[] _phoneToPcKey;
    private readonly byte[] _pcToPhoneKey;

    private ulong _nextOutboundSequence;
    private bool _outboundExhausted;
    private ulong? _lastInboundSequence;
    private bool _closed;

    private RrrSessionCipher(uint sessionId, SessionRole role, byte[] phoneToPcKey, byte[] pcToPhoneKey)
    {
        _sessionId = sessionId;
        _role = role;
        _phoneToPcKey = phoneToPcKey;
        _pcToPhoneKey = pcToPhoneKey;
    }

    public uint SessionId => _sessionId;

    public SessionRole Role => _role;

    public static RrrSessionCipher FromPrk(byte[] prk, uint sessionId, SessionRole role)
    {
        if (prk is null || prk.Length != KeySize)
        {
            throw new RrrProtocolException("invalid HKDF PRK length");
        }

        if (sessionId == 0)
        {
            throw new RrrProtocolException("encrypted session requires a non-zero session id");
        }

        byte[] phoneToPcKey = CryptoPrimitives.HkdfExpand(prk, "RRR/v1/aes-256-gcm/phone-to-pc", KeySize);
        byte[] pcToPhoneKey = CryptoPrimitives.HkdfExpand(prk, "RRR/v1/aes-256-gcm/pc-to-phone", KeySize);
        return new RrrSessionCipher(sessionId, role, phoneToPcKey, pcToPhoneKey);
    }

    public byte[] Seal(RrrMessageType type, byte[] plaintext)
    {
        if (plaintext is null)
        {
            throw new RrrProtocolException("missing plaintext");
        }

        lock (_gate)
        {
            RequireOpen();
            if (!IsAllowed(type, OutboundTypes()))
            {
                throw new RrrProtocolException("message type is not allowed in this direction");
            }

            if (_outboundExhausted)
            {
                throw new RrrProtocolException("session sequence number is exhausted");
            }

            ulong sequence = _nextOutboundSequence;
            byte[] header = RrrFrame.Create(type, _sessionId, sequence, ReadOnlySpan<byte>.Empty);
            byte[] ciphertextAndTag = Encrypt(OutboundKey(), Nonce(sequence), header, plaintext);
            byte[] protectedFrame = RrrFrame.Create(type, _sessionId, sequence, ciphertextAndTag);

            if (sequence == ulong.MaxValue)
            {
                _outboundExhausted = true;
            }
            else
            {
                _nextOutboundSequence = sequence + 1;
            }

            return protectedFrame;
        }
    }

    public byte[] Open(byte[] frame) =>
        OpenIfFresh(frame) ?? throw new RrrProtocolException("frame is a duplicate or older than the last accepted frame");

    public byte[]? OpenIfFresh(byte[] frame)
    {
        lock (_gate)
        {
            RequireOpen();
            (RrrMessageType type, uint sessionId, ulong sequence, byte[] payload) = RrrFrame.Parse(frame);

            if (!IsAllowed(type, InboundTypes()))
            {
                throw new RrrProtocolException("message type is not allowed in this direction");
            }

            if (sessionId != _sessionId)
            {
                throw new RrrProtocolException("frame belongs to another session");
            }

            if (payload.Length < TagSize)
            {
                throw new RrrProtocolException("protected payload is shorter than its GCM tag");
            }

            if (_lastInboundSequence is ulong lastAccepted && sequence <= lastAccepted)
            {
                return null;
            }

            byte[] header = RrrFrame.Create(type, sessionId, sequence, ReadOnlySpan<byte>.Empty);
            byte[] plaintext = Decrypt(InboundKey(), Nonce(sequence), header, payload);
            _lastInboundSequence = sequence;
            return plaintext;
        }
    }

    public void Dispose()
    {
        lock (_gate)
        {
            if (_closed)
            {
                return;
            }

            CryptographicOperations.ZeroMemory(_phoneToPcKey);
            CryptographicOperations.ZeroMemory(_pcToPhoneKey);
            _closed = true;
        }
    }

    private byte[] OutboundKey() => _role == SessionRole.Phone ? _phoneToPcKey : _pcToPhoneKey;

    private byte[] InboundKey() => _role == SessionRole.Phone ? _pcToPhoneKey : _phoneToPcKey;

    private RrrMessageType[] OutboundTypes() =>
        _role == SessionRole.Phone
            ? PhoneToPcTypes.Concat(BidirectionalTypes).ToArray()
            : PcToPhoneTypes.Concat(BidirectionalTypes).ToArray();

    private RrrMessageType[] InboundTypes() =>
        _role == SessionRole.Phone
            ? PcToPhoneTypes.Concat(BidirectionalTypes).ToArray()
            : PhoneToPcTypes.Concat(BidirectionalTypes).ToArray();

    private static bool IsAllowed(RrrMessageType type, RrrMessageType[] allowed) => Array.IndexOf(allowed, type) >= 0;

    private byte[] Nonce(ulong sequence)
    {
        byte[] nonce = new byte[NonceSize];
        BinaryPrimitives.WriteUInt32BigEndian(nonce.AsSpan(0, 4), _sessionId);
        BinaryPrimitives.WriteUInt64BigEndian(nonce.AsSpan(4, 8), sequence);
        return nonce;
    }

    private void RequireOpen()
    {
        if (_closed)
        {
            throw new RrrProtocolException("session cipher is closed");
        }
    }

    private static byte[] Encrypt(byte[] key, byte[] nonce, byte[] aad, byte[] plaintext)
    {
        GcmBlockCipher cipher = new(new AesEngine());
        cipher.Init(true, new AeadParameters(new KeyParameter(key), TagBits, nonce, aad));
        byte[] output = new byte[cipher.GetOutputSize(plaintext.Length)];
        int length = cipher.ProcessBytes(plaintext, 0, plaintext.Length, output, 0);
        cipher.DoFinal(output, length);
        return output;
    }

    private static byte[] Decrypt(byte[] key, byte[] nonce, byte[] aad, byte[] ciphertextAndTag)
    {
        GcmBlockCipher cipher = new(new AesEngine());
        cipher.Init(false, new AeadParameters(new KeyParameter(key), TagBits, nonce, aad));
        byte[] output = new byte[cipher.GetOutputSize(ciphertextAndTag.Length)];
        try
        {
            int length = cipher.ProcessBytes(ciphertextAndTag, 0, ciphertextAndTag.Length, output, 0);
            cipher.DoFinal(output, length);
            return output;
        }
        catch (InvalidCipherTextException)
        {
            throw new RrrProtocolException("session authentication failed");
        }
    }
}
