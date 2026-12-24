using Rrr.Companion.Protocol;
using Xunit;

namespace Rrr.Companion.Tests;

public sealed class RrrStateCodecTests
{
    [Fact]
    public void DecodesKeyboardVector()
    {
        byte[] payload = Convert.FromHexString("0102020405");
        InputState state = RrrStateCodec.Decode(DeviceKind.Keyboard, payload);
        KeyboardState keyboard = Assert.IsType<KeyboardState>(state);
        Assert.Equal(2, keyboard.Modifiers);
        Assert.Equal(new byte[] { 0x04, 0x05 }, keyboard.Usages.ToArray());
    }

    [Fact]
    public void DecodesMouseVector()
    {
        byte[] payload = Convert.FromHexString("0101000003e8fffffe0c00000078ffffff88");
        InputState state = RrrStateCodec.Decode(DeviceKind.Mouse, payload);
        MouseState mouse = Assert.IsType<MouseState>(state);
        Assert.Equal(1, mouse.Buttons);
        Assert.Equal(1000, mouse.X);
        Assert.Equal(-500, mouse.Y);
        Assert.Equal(120, mouse.WheelVertical);
        Assert.Equal(-120, mouse.WheelHorizontal);
    }

    [Fact]
    public void DecodesGamepadVector()
    {
        byte[] payload = Convert.FromHexString("01001502800000007fffffffff00");
        InputState state = RrrStateCodec.Decode(DeviceKind.Xbox, payload);
        GamepadState gamepad = Assert.IsType<GamepadState>(state);
        Assert.Equal(0x0015, gamepad.Buttons);
        Assert.Equal(2, gamepad.Dpad);
        Assert.Equal(short.MinValue, gamepad.LeftX);
        Assert.Equal(short.MaxValue, gamepad.RightX);
        Assert.Equal(-1, gamepad.RightY);
        Assert.Equal(255, gamepad.LeftTrigger);
    }

    [Fact]
    public void RejectsUnsortedKeyboardUsages()
    {
        byte[] payload = Convert.FromHexString("0100020504");
        Assert.Throws<RrrProtocolException>(() => RrrStateCodec.Decode(DeviceKind.Keyboard, payload));
    }

    [Fact]
    public void RejectsReservedMouseBits()
    {
        byte[] payload = Convert.FromHexString("012000000000000000000000000000000000");
        Assert.Throws<RrrProtocolException>(() => RrrStateCodec.Decode(DeviceKind.Mouse, payload));
    }
}
