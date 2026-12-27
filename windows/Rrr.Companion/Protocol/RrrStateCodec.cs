using System.Buffers.Binary;
using System.Text;

namespace Rrr.Companion.Protocol;

public enum RrrDeviceType : byte
{
    Keyboard = 0x01,
    Mouse = 0x02,
    Desktop = 0x03,
    Xbox = 0x10,
    Ps4 = 0x11,
    Ps5 = 0x12,
    ArcadeXbox = 0x13,
    ArcadePs4 = 0x14,
}

public abstract record RrrInputState;

public sealed record RrrKeyboardState(byte Modifiers, byte[] Usages) : RrrInputState;

public sealed record RrrUnicodeState(string Text) : RrrInputState;

public sealed record RrrMouseState(
    byte Buttons,
    int X,
    int Y,
    int WheelVertical,
    int WheelHorizontal) : RrrInputState;

public sealed record RrrGamepadState(
    ushort Buttons,
    byte Dpad,
    short LeftX,
    short LeftY,
    short RightX,
    short RightY,
    byte LeftTrigger,
    byte RightTrigger) : RrrInputState;

public static class RrrGamepadButtons
{
    public const ushort A = 1 << 0;
    public const ushort B = 1 << 1;
    public const ushort X = 1 << 2;
    public const ushort Y = 1 << 3;
    public const ushort LeftShoulder = 1 << 4;
    public const ushort RightShoulder = 1 << 5;
    public const ushort Back = 1 << 6;
    public const ushort Start = 1 << 7;
    public const ushort LeftThumb = 1 << 8;
    public const ushort RightThumb = 1 << 9;
    public const ushort Guide = 1 << 10;
    public const ushort Touchpad = 1 << 11;
    public const ushort Mute = 1 << 12;
    public const ushort Share = 1 << 13;
    public const ushort ReservedMask = 0xc000;
}

public static class RrrStateCodec
{
    private const byte SchemaVersion = 0x01;

    public static RrrInputState Decode(RrrDeviceType device, ReadOnlySpan<byte> payload)
    {
        if (payload.IsEmpty || payload[0] != SchemaVersion)
        {
            throw new RrrProtocolException("unsupported STATE schema");
        }

        ReadOnlySpan<byte> body = payload[1..];
        return device switch
        {
            RrrDeviceType.Desktop => DecodeDesktop(body),
            RrrDeviceType.Keyboard => DecodeKeyboard(body),
            RrrDeviceType.Mouse => DecodeMouse(body),
            RrrDeviceType.Xbox or RrrDeviceType.Ps4 or RrrDeviceType.Ps5 or
                RrrDeviceType.ArcadeXbox or RrrDeviceType.ArcadePs4 => DecodeGamepad(body),
            _ => throw new RrrProtocolException("unsupported input device"),
        };
    }

    private static RrrInputState DecodeDesktop(ReadOnlySpan<byte> body)
    {
        if (body.IsEmpty)
        {
            throw new RrrProtocolException("desktop STATE is missing its input type");
        }

        return body[0] switch
        {
            (byte)RrrDeviceType.Keyboard => DecodeKeyboard(body[1..]),
            (byte)RrrDeviceType.Mouse => DecodeMouse(body[1..]),
            0x03 => DecodeUnicode(body[1..]),
            _ => throw new RrrProtocolException("unsupported desktop input type"),
        };
    }

    private static RrrUnicodeState DecodeUnicode(ReadOnlySpan<byte> body)
    {
        if (body.IsEmpty)
        {
            throw new RrrProtocolException("truncated unicode STATE");
        }

        int byteCount = body[0];
        if (byteCount is < 1 or > 64 || body.Length != 1 + byteCount)
        {
            throw new RrrProtocolException("invalid unicode STATE length");
        }

        try
        {
            string text = new UTF8Encoding(false, true).GetString(body[1..]);
            return new RrrUnicodeState(text);
        }
        catch (DecoderFallbackException exception)
        {
            throw new RrrProtocolException($"invalid UTF-8 unicode STATE: {exception.Message}");
        }
    }

    private static RrrKeyboardState DecodeKeyboard(ReadOnlySpan<byte> body)
    {
        if (body.Length < 2)
        {
            throw new RrrProtocolException("truncated keyboard STATE");
        }

        byte modifiers = body[0];
        int count = body[1];
        if (count > 32 || body.Length != 2 + count)
        {
            throw new RrrProtocolException("invalid keyboard STATE length");
        }

        byte[] usages = body[2..].ToArray();
        for (int index = 0; index < usages.Length; index++)
        {
            if (usages[index] is < 0x04 or > 0xdf ||
                (index > 0 && usages[index - 1] >= usages[index]))
            {
                throw new RrrProtocolException("invalid or unordered keyboard usages");
            }
        }

        return new RrrKeyboardState(modifiers, usages);
    }

    private static RrrMouseState DecodeMouse(ReadOnlySpan<byte> body)
    {
        if (body.Length != 17 || (body[0] & 0xe0) != 0)
        {
            throw new RrrProtocolException("invalid mouse STATE");
        }

        return new RrrMouseState(
            body[0],
            BinaryPrimitives.ReadInt32BigEndian(body[1..5]),
            BinaryPrimitives.ReadInt32BigEndian(body[5..9]),
            BinaryPrimitives.ReadInt32BigEndian(body[9..13]),
            BinaryPrimitives.ReadInt32BigEndian(body[13..17]));
    }

    private static RrrGamepadState DecodeGamepad(ReadOnlySpan<byte> body)
    {
        if (body.Length != 13)
        {
            throw new RrrProtocolException("invalid gamepad STATE length");
        }

        ushort buttons = BinaryPrimitives.ReadUInt16BigEndian(body[..2]);
        byte dpad = body[2];
        if ((buttons & RrrGamepadButtons.ReservedMask) != 0 || dpad > 8)
        {
            throw new RrrProtocolException("invalid gamepad STATE fields");
        }

        return new RrrGamepadState(
            buttons,
            dpad,
            BinaryPrimitives.ReadInt16BigEndian(body[3..5]),
            BinaryPrimitives.ReadInt16BigEndian(body[5..7]),
            BinaryPrimitives.ReadInt16BigEndian(body[7..9]),
            BinaryPrimitives.ReadInt16BigEndian(body[9..11]),
            body[11],
            body[12]);
    }
}
