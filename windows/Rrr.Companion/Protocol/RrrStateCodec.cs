using System.Buffers.Binary;

namespace Rrr.Companion.Protocol;

/// <summary>
/// Décode les charges utiles STATE selon docs/protocole.md, section STATE.
/// Refuse toute taille incorrecte, tout champ réservé non nul ou tout usage invalide.
/// </summary>
public static class RrrStateCodec
{
    private const byte SchemaVersion = 0x01;
    private const int KeyboardMinPayloadLength = 3;
    private const int KeyboardMaxPayloadLength = 3 + 32;
    private const int MousePayloadLength = 1 + 1 + 4 + 4 + 4 + 4;
    private const int GamepadPayloadLength = 1 + 2 + 1 + 2 + 2 + 2 + 2 + 1 + 1;

    public static InputState Decode(DeviceKind device, ReadOnlySpan<byte> payload)
    {
        if (payload.IsEmpty || payload[0] != SchemaVersion)
        {
            throw new RrrProtocolException("unsupported STATE schema");
        }

        ReadOnlySpan<byte> body = payload[1..];
        return device switch
        {
            DeviceKind.Keyboard => DecodeKeyboard(body),
            DeviceKind.Mouse => DecodeMouse(body),
            DeviceKind.Xbox or DeviceKind.Ps4 or DeviceKind.Ps5 => DecodeGamepad(body),
            _ => throw new RrrProtocolException("unsupported device for STATE"),
        };
    }

    private static KeyboardState DecodeKeyboard(ReadOnlySpan<byte> body)
    {
        if (body.Length < 2 || body.Length > KeyboardMaxPayloadLength - 1)
        {
            throw new RrrProtocolException("invalid keyboard STATE length");
        }

        byte modifiers = body[0];
        int count = body[1];
        if (count > 32 || body.Length != 2 + count)
        {
            throw new RrrProtocolException("invalid keyboard usage count");
        }

        byte[] usages = new byte[count];
        int previous = 0;
        for (int i = 0; i < count; i++)
        {
            byte usage = body[2 + i];
            if (usage < 0x04 || usage > 0xDF)
            {
                throw new RrrProtocolException("invalid HID keyboard usage");
            }

            if (usage <= previous)
            {
                throw new RrrProtocolException("keyboard usages must be strictly increasing");
            }

            usages[i] = usage;
            previous = usage;
        }

        return new KeyboardState(modifiers, usages);
    }

    private static MouseState DecodeMouse(ReadOnlySpan<byte> body)
    {
        if (body.Length != MousePayloadLength - 1)
        {
            throw new RrrProtocolException("invalid mouse STATE length");
        }

        byte buttons = body[0];
        if ((buttons & 0xE0) != 0)
        {
            throw new RrrProtocolException("reserved mouse button bits must be zero");
        }

        return new MouseState(
            buttons,
            BinaryPrimitives.ReadInt32BigEndian(body.Slice(1, 4)),
            BinaryPrimitives.ReadInt32BigEndian(body.Slice(5, 4)),
            BinaryPrimitives.ReadInt32BigEndian(body.Slice(9, 4)),
            BinaryPrimitives.ReadInt32BigEndian(body.Slice(13, 4)));
    }

    private static GamepadState DecodeGamepad(ReadOnlySpan<byte> body)
    {
        if (body.Length != GamepadPayloadLength - 1)
        {
            throw new RrrProtocolException("invalid gamepad STATE length");
        }

        ushort buttons = BinaryPrimitives.ReadUInt16BigEndian(body.Slice(0, 2));
        if ((buttons & 0xF800) != 0)
        {
            throw new RrrProtocolException("reserved gamepad button bits must be zero");
        }

        byte dpad = body[2];
        if (dpad > 8)
        {
            throw new RrrProtocolException("invalid d-pad value");
        }

        return new GamepadState(
            buttons,
            dpad,
            BinaryPrimitives.ReadInt16BigEndian(body.Slice(3, 2)),
            BinaryPrimitives.ReadInt16BigEndian(body.Slice(5, 2)),
            BinaryPrimitives.ReadInt16BigEndian(body.Slice(7, 2)),
            BinaryPrimitives.ReadInt16BigEndian(body.Slice(9, 2)),
            body[11],
            body[12]);
    }
}
