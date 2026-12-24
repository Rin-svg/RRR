using System.Buffers.Binary;

namespace Rrr.Companion.Protocol;

public enum RrrMessageType : byte
{
    Hello = 0x01,
    Pair = 0x02,
    Open = 0x03,
    Ready = 0x04,
    HelloAck = 0x05,
    State = 0x10,
    Ping = 0x20,
    Pong = 0x21,
    Close = 0x30,
    Error = 0x3F,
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

    public static (RrrMessageType Type, uint SessionId, ulong Sequence, byte[] Payload) Parse(byte[] frame)
    {
        if (frame is null || frame.Length < HeaderLength || frame.Length > MaxMessageLength)
        {
            throw new RrrProtocolException("invalid frame length");
        }

        if (frame[0] != (byte)'R' || frame[1] != (byte)'R' || frame[2] != (byte)'R' || frame[3] != Version)
        {
            throw new RrrProtocolException("invalid frame header");
        }

        if (!Enum.IsDefined(typeof(RrrMessageType), frame[4]))
        {
            throw new RrrProtocolException("unknown message type");
        }

        RrrMessageType type = (RrrMessageType)frame[4];
        uint sessionId = BinaryPrimitives.ReadUInt32BigEndian(frame.AsSpan(5, 4));
        ulong sequence = BinaryPrimitives.ReadUInt64BigEndian(frame.AsSpan(9, 8));
        return (type, sessionId, sequence, frame[HeaderLength..]);
    }

    public static byte[] ParsePayload(byte[] frame, RrrMessageType expectedType, uint expectedSessionId, ulong expectedSequence)
    {
        (RrrMessageType type, uint sessionId, ulong sequence, byte[] payload) = Parse(frame);

        if (type != expectedType)
        {
            throw new RrrProtocolException("unexpected message type");
        }

        if (sessionId != expectedSessionId)
        {
            throw new RrrProtocolException("unexpected session id");
        }

        if (sequence != expectedSequence)
        {
            throw new RrrProtocolException("unexpected sequence");
        }

        return payload;
    }

    public static void Validate(byte[] frame, RrrMessageType expectedType, uint expectedSessionId, ulong expectedSequence)
    {
        _ = ParsePayload(frame, expectedType, expectedSessionId, expectedSequence);
    }
}
