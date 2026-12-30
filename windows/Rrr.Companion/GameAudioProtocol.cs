using System.Buffers.Binary;
using System.Security.Cryptography;

namespace Rrr.Companion;

internal readonly record struct AudioPacketHeader(
    byte Type,
    byte Flags,
    uint SessionId,
    uint Sequence,
    uint TimestampSamples,
    int Codec,
    int Channels);

/// <summary>
/// En-tête et chiffrement AES-256-GCM du protocole audio v2 (cahier §5) :
/// - 48 kHz stéréo PCM 16 bits, trames de 5 ms (240 échantillons/canal = 960 octets),
/// - En-tête 18 octets (little-endian, AAD GCM),
/// - Charge utile chiffrée variable (960 octets Audio, 0 Silence, ASCII Control),
/// - Tag GCM 16 octets -> total PCM = 994 octets (&lt; 1 400 octets MTU).
/// </summary>
internal static class GameAudioProtocol
{
    public const byte Signature = 0x52; // 'R'
    public const byte Version = 0x02;

    public const byte TypeAudio = 1;
    public const byte TypeSilence = 2;
    public const byte TypeControl = 3;

    public const byte FlagStart = 0x01;
    public const byte FlagDiscontinuity = 0x02;
    public const byte FlagRedundancy = 0x04;

    public const int CodecPcm = 0;
    public const int ChannelsMono = 1;
    public const int ChannelsStereo = 2;

    public const int HeaderBytes = 18;
    public const int TagBytes = 16;
    public const int KeyBytes = 32;
    public const int NonceBytes = 12;
    public const int MaxPacketBytes = 1_400;

    public const int SampleRateHz = 48_000;
    public const int FrameDurationMs = 5;
    public const int FrameSamplesPerChannel = SampleRateHz * FrameDurationMs / 1000; // 240
    public const int FrameSamplesInterleaved = FrameSamplesPerChannel * ChannelsStereo; // 480
    public const int FramePcmBytes = FrameSamplesInterleaved * 2; // 960
    public const int AudioPacketBytes = HeaderBytes + FramePcmBytes + TagBytes; // 994
    public const int SilencePacketBytes = HeaderBytes + TagBytes; // 34

    private const uint DirectionPhoneToPc = 0x8000_0000u;
    private const uint DirectionPcToPhone = 0u;

    public static byte EncodeCodecChannels(int codec, int channels) =>
        (byte)(((codec & 0x07) << 2) | (channels & 0x03));

    public static bool HasKnownMagicButWrongVersion(ReadOnlySpan<byte> data) =>
        data.Length >= 2 && data[0] == Signature && data[1] != Version;

    public static void WriteHeader(
        Span<byte> dst,
        byte type,
        byte flags,
        uint sessionId,
        uint sequence,
        uint timestampSamples,
        int codec = CodecPcm,
        int channels = ChannelsStereo)
    {
        dst[0] = Signature;
        dst[1] = Version;
        dst[2] = type;
        dst[3] = flags;
        BinaryPrimitives.WriteUInt32LittleEndian(dst.Slice(4, 4), sessionId);
        BinaryPrimitives.WriteUInt32LittleEndian(dst.Slice(8, 4), sequence);
        BinaryPrimitives.WriteUInt32LittleEndian(dst.Slice(12, 4), timestampSamples);
        dst[16] = EncodeCodecChannels(codec, channels);
        dst[17] = 0;
    }

    public static bool TryReadHeader(ReadOnlySpan<byte> src, out AudioPacketHeader header)
    {
        header = default;
        if (src.Length < HeaderBytes + TagBytes)
        {
            return false;
        }
        if (src[0] != Signature || src[1] != Version)
        {
            return false;
        }

        byte type = src[2];
        byte flags = src[3];
        uint sessionId = BinaryPrimitives.ReadUInt32LittleEndian(src.Slice(4, 4));
        uint sequence = BinaryPrimitives.ReadUInt32LittleEndian(src.Slice(8, 4));
        uint timestamp = BinaryPrimitives.ReadUInt32LittleEndian(src.Slice(12, 4));
        byte cc = src[16];
        header = new AudioPacketHeader(type, flags, sessionId, sequence, timestamp, (cc >> 2) & 0x07, cc & 0x03);
        return true;
    }

    public static void BuildNonce(
        Span<byte> dst,
        uint sessionId,
        uint sequence,
        byte type,
        byte flags,
        bool fromPhone)
    {
        BinaryPrimitives.WriteUInt32LittleEndian(dst.Slice(0, 4), sessionId);
        BinaryPrimitives.WriteUInt32LittleEndian(dst.Slice(4, 4), sequence);
        uint dir = fromPhone ? DirectionPhoneToPc : DirectionPcToPhone;
        uint tag = dir | ((uint)flags << 8) | type;
        BinaryPrimitives.WriteUInt32LittleEndian(dst.Slice(8, 4), tag);
    }

    public static int SealPacket(
        ReadOnlySpan<byte> key,
        uint sessionId,
        byte type,
        byte flags,
        uint sequence,
        uint timestampSamples,
        ReadOnlySpan<byte> plaintext,
        Span<byte> output,
        bool fromPhone = false,
        int codec = CodecPcm,
        int channels = ChannelsStereo)
    {
        int totalLength = HeaderBytes + plaintext.Length + TagBytes;
        if (totalLength > MaxPacketBytes || output.Length < totalLength)
        {
            throw new ArgumentException($"Audio packet size {totalLength} exceeds bounds.");
        }

        Span<byte> aad = output[..HeaderBytes];
        WriteHeader(aad, type, flags, sessionId, sequence, timestampSamples, codec, channels);

        Span<byte> nonce = stackalloc byte[NonceBytes];
        BuildNonce(nonce, sessionId, sequence, type, flags, fromPhone);

        Span<byte> ciphertext = output.Slice(HeaderBytes, plaintext.Length);
        Span<byte> tag = output.Slice(HeaderBytes + plaintext.Length, TagBytes);
        using AesGcm aes = new(key, TagBytes);
        aes.Encrypt(nonce, plaintext, ciphertext, tag, aad);
        return totalLength;
    }

    public static bool TryOpenPacket(
        ReadOnlySpan<byte> key,
        uint expectedSessionId,
        ReadOnlySpan<byte> packet,
        Span<byte> plaintextOut,
        out AudioPacketHeader header,
        out int plaintextLength,
        bool fromPhone = true)
    {
        plaintextLength = 0;
        if (!TryReadHeader(packet, out header))
        {
            return false;
        }
        if (header.SessionId != expectedSessionId)
        {
            return false;
        }

        int cipherLen = packet.Length - HeaderBytes - TagBytes;
        if (cipherLen < 0 || plaintextOut.Length < cipherLen)
        {
            return false;
        }

        Span<byte> nonce = stackalloc byte[NonceBytes];
        BuildNonce(nonce, header.SessionId, header.Sequence, header.Type, header.Flags, fromPhone);

        ReadOnlySpan<byte> aad = packet[..HeaderBytes];
        ReadOnlySpan<byte> ciphertext = packet.Slice(HeaderBytes, cipherLen);
        ReadOnlySpan<byte> tag = packet.Slice(HeaderBytes + cipherLen, TagBytes);
        try
        {
            using AesGcm aes = new(key, TagBytes);
            aes.Decrypt(nonce, ciphertext, tag, plaintextOut[..cipherLen], aad);
            plaintextLength = cipherLen;
            return true;
        }
        catch (CryptographicException)
        {
            return false;
        }
    }
}
