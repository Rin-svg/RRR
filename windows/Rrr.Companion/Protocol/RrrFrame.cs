using System.Buffers.Binary;

namespace Rrr.Companion.Protocol;

public enum RrrMessageType : byte
{
    Hello = 0x01,
    Pair = 0x02,
    Open = 0x03,
    Ready = 0x04,
    HelloAck = 0x05,
    Discover = 0x06,
    DiscoverAck = 0x07,
    State = 0x10,
    Ping = 0x20,
    Pong = 0x21,
    Close = 0x30,
    Error = 0x3f,
}

public sealed record RrrPacket(
    RrrMessageType Type,
    uint SessionId,
    ulong Sequence,
    byte[] Payload);

public static class RrrFrame
{
    public const int HeaderLength = 17;
    public const int MaxMessageLength = 1200;
    private const byte Version = 0x01;

    public static byte[] Create(RrrMessageType type, uint sessionId, ulong sequence, ReadOnlySpan<byte> payload)
    {
        if (!Enum.IsDefined(type))
        {
            throw new RrrProtocolException("unknown message type");
        }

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

    public static RrrPacket Decode(ReadOnlySpan<byte> frame)
    {
        if (frame.Length < HeaderLength || frame.Length > MaxMessageLength)
        {
            throw new RrrProtocolException("invalid frame length");
        }

        if (frame[0] != (byte)'R' || frame[1] != (byte)'R' || frame[2] != (byte)'R' || frame[3] != Version)
        {
            throw new RrrProtocolException("invalid frame header");
        }

        RrrMessageType type = (RrrMessageType)frame[4];
        if (!Enum.IsDefined(type))
        {
            throw new RrrProtocolException("unknown message type");
        }

        return new RrrPacket(
            type,
            BinaryPrimitives.ReadUInt32BigEndian(frame.Slice(5, 4)),
            BinaryPrimitives.ReadUInt64BigEndian(frame.Slice(9, 8)),
            frame[HeaderLength..].ToArray());
    }

    public static byte[] CreateRfcomm(
        RrrMessageType type,
        uint sessionId,
        ulong sequence,
        ReadOnlySpan<byte> payload)
    {
        byte[] message = Create(type, sessionId, sequence, payload);
        byte[] frame = new byte[sizeof(ushort) + message.Length];
        BinaryPrimitives.WriteUInt16BigEndian(frame, checked((ushort)message.Length));
        message.CopyTo(frame.AsSpan(sizeof(ushort)));
        return frame;
    }

    public static byte[] DecodeRfcomm(ReadOnlySpan<byte> frame)
    {
        if (frame.Length < sizeof(ushort))
        {
            throw new RrrProtocolException("truncated RFCOMM length prefix");
        }

        int length = BinaryPrimitives.ReadUInt16BigEndian(frame);
        if (length is < HeaderLength or > MaxMessageLength || frame.Length != sizeof(ushort) + length)
        {
            throw new RrrProtocolException("invalid RFCOMM frame length");
        }

        _ = Decode(frame[sizeof(ushort)..]);
        return frame[sizeof(ushort)..].ToArray();
    }

    public static byte[] ParsePayload(
        byte[] frame,
        RrrMessageType expectedType,
        uint expectedSessionId,
        ulong expectedSequence)
    {
        if (frame is null)
        {
            throw new RrrProtocolException("missing frame");
        }

        RrrPacket packet = Decode(frame);
        if (packet.Type != expectedType)
        {
            throw new RrrProtocolException("unexpected message type");
        }

        if (packet.SessionId != expectedSessionId)
        {
            throw new RrrProtocolException("unexpected session id");
        }

        if (packet.Sequence != expectedSequence)
        {
            throw new RrrProtocolException("unexpected sequence");
        }

        return packet.Payload;
    }

    public static void Validate(byte[] frame, RrrMessageType expectedType, uint expectedSessionId, ulong expectedSequence)
    {
        _ = ParsePayload(frame, expectedType, expectedSessionId, expectedSequence);
    }
}
