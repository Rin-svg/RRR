namespace Rrr.Companion.Protocol;

public enum DeviceKind : byte
{
    Keyboard = 0x01,
    Mouse = 0x02,
    Xbox = 0x10,
    Ps4 = 0x11,
    Ps5 = 0x12,
}

public static class DeviceKinds
{
    public static bool TryFromWire(byte value, out DeviceKind device)
    {
        device = value switch
        {
            0x01 => DeviceKind.Keyboard,
            0x02 => DeviceKind.Mouse,
            0x10 => DeviceKind.Xbox,
            0x11 => DeviceKind.Ps4,
            0x12 => DeviceKind.Ps5,
            _ => default,
        };
        return value is 0x01 or 0x02 or 0x10 or 0x11 or 0x12;
    }

    public static bool IsGamepad(DeviceKind device) =>
        device is DeviceKind.Xbox or DeviceKind.Ps4 or DeviceKind.Ps5;
}

public abstract record InputState;

public sealed record KeyboardState(byte Modifiers, IReadOnlyList<byte> Usages) : InputState;

public sealed record MouseState(
    byte Buttons,
    int X,
    int Y,
    int WheelVertical,
    int WheelHorizontal) : InputState;

public sealed record GamepadState(
    ushort Buttons,
    byte Dpad,
    short LeftX,
    short LeftY,
    short RightX,
    short RightY,
    byte LeftTrigger,
    byte RightTrigger) : InputState;
