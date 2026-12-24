using System.Buffers.Binary;

namespace Rrr.Companion.Protocol;

public enum RrrMessageType : byte
{
    Hello = 0x01,
    Pair = 0x02,
    HelloAck = 0x05,
}

public static class RrrFrame
{
    public const int HeaderLength = 17;
    public const int MaxMessageLength = 1200;
    private const byte Version = 0x01;

    public static byte[] Create(RrrMessageType type, uint sessionId, ulong sequence, ReadOnlySpan<byte> payload)
    {
        if (payload.Length + HeaderLength > MaxMessageLength)
        {
            throw new RrrProtocolException("message exceeds maximum size");
        }

        byte[] frame = new byte[HeaderLength + payload.Length];
        frame[0] = (byte)'R';
        frame[1] = (byte)'R';
        frame[2] = (byte)'R';
        frame[3] = Version;
        frame[4] = (byte)type;
        BinaryPrimitives.WriteUInt32BigEndian(frame.AsSpan(5, 4), sessionId);
        BinaryPrimitives.WriteUInt64BigEndian(frame.AsSpan(9, 8), sequence);
        payload.CopyTo(frame.AsSpan(HeaderLength));
        return frame;
    }

    public static byte[] ParsePayload(byte[] frame, RrrMessageType expectedType, uint expectedSessionId, ulong expectedSequence)
    {
        if (frame is null || frame.Length < HeaderLength || frame.Length > MaxMessageLength)
        {
            throw new RrrProtocolException("invalid frame length");
        }

        if (frame[0] != (byte)'R' || frame[1] != (byte)'R' || frame[2] != (byte)'R' || frame[3] != Version)
        {
            throw new RrrProtocolException("invalid frame header");
        }

        if (frame[4] != (byte)expectedType)
        {
            throw new RrrProtocolException("unexpected message type");
        }

        if (BinaryPrimitives.ReadUInt32BigEndian(frame.AsSpan(5, 4)) != expectedSessionId)
        {
            throw new RrrProtocolException("unexpected session id");
        }

        if (BinaryPrimitives.ReadUInt64BigEndian(frame.AsSpan(9, 8)) != expectedSequence)
        {
            throw new RrrProtocolException("unexpected sequence");
        }

        return frame[HeaderLength..];
    }

    public static void Validate(byte[] frame, RrrMessageType expectedType, uint expectedSessionId, ulong expectedSequence)
    {
        _ = ParsePayload(frame, expectedType, expectedSessionId, expectedSequence);
    }
}
