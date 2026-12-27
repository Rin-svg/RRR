using Rrr.Companion.Protocol;
using Xunit;

namespace Rrr.Companion.Tests;

public sealed class RrrStateCodecTests
{
    [Fact]
    public void DecodesKeyboardMouseAndGamepadStates()
    {
        RrrKeyboardState keyboard = Assert.IsType<RrrKeyboardState>(
            RrrStateCodec.Decode(RrrDeviceType.Keyboard, [0x01, 0x02, 0x02, 0x04, 0x05]));
        Assert.Equal(0x02, keyboard.Modifiers);
        Assert.Equal([0x04, 0x05], keyboard.Usages);

        RrrMouseState mouse = Assert.IsType<RrrMouseState>(
            RrrStateCodec.Decode(RrrDeviceType.Mouse, [
                0x01, 0x01,
                0xff, 0xff, 0xff, 0xfe,
                0x00, 0x00, 0x00, 0x05,
                0x00, 0x00, 0x00, 0x10,
                0xff, 0xff, 0xff, 0xf0,
            ]));
        Assert.Equal(-2, mouse.X);
        Assert.Equal(5, mouse.Y);
        Assert.Equal(16, mouse.WheelVertical);
        Assert.Equal(-16, mouse.WheelHorizontal);

        RrrGamepadState gamepad = Assert.IsType<RrrGamepadState>(
            RrrStateCodec.Decode(RrrDeviceType.Ps5, [
                0x01, 0x01, 0x08, 0x08,
                0x80, 0x00, 0x7f, 0xff, 0x7f, 0xff, 0x80, 0x00,
                0x40, 0xc0,
            ]));
        Assert.Equal(0x0108, gamepad.Buttons);
        Assert.Equal(0x08, gamepad.Dpad);
        Assert.Equal(short.MinValue, gamepad.LeftX);
        Assert.Equal(short.MaxValue, gamepad.RightX);
        Assert.Equal((byte)0x40, gamepad.LeftTrigger);
        Assert.Equal((byte)0xc0, gamepad.RightTrigger);
    }

    [Fact]
    public void DecodesKeyboardAndMouseStatesWithinDesktopSession()
    {
        RrrKeyboardState keyboard = Assert.IsType<RrrKeyboardState>(
            RrrStateCodec.Decode(RrrDeviceType.Desktop, [0x01, 0x01, 0x02, 0x02, 0x04, 0x05]));
        Assert.Equal(0x02, keyboard.Modifiers);
        Assert.Equal([0x04, 0x05], keyboard.Usages);

        RrrMouseState mouse = Assert.IsType<RrrMouseState>(
            RrrStateCodec.Decode(RrrDeviceType.Desktop, [
                0x01, 0x02, 0x01,
                0x00, 0x00, 0x03, 0xe8,
                0xff, 0xff, 0xfe, 0x0c,
                0x00, 0x00, 0x00, 0x78,
                0xff, 0xff, 0xff, 0x88,
            ]));
        Assert.Equal(1, mouse.Buttons);
        Assert.Equal(1000, mouse.X);
        Assert.Equal(-500, mouse.Y);
        Assert.Equal(120, mouse.WheelVertical);
        Assert.Equal(-120, mouse.WheelHorizontal);

        RrrUnicodeState unicode = Assert.IsType<RrrUnicodeState>(
            RrrStateCodec.Decode(RrrDeviceType.Desktop, [0x01, 0x03, 0x02, 0xc3, 0xa9]));
        Assert.Equal("é", unicode.Text);
    }

    [Fact]
    public void RejectsUnsupportedSchemaMalformedUsageAndReservedMouseBits()
    {
        Assert.Throws<RrrProtocolException>(() =>
            RrrStateCodec.Decode(RrrDeviceType.Keyboard, [0x02, 0x00, 0x00]));
        Assert.Throws<RrrProtocolException>(() =>
            RrrStateCodec.Decode(RrrDeviceType.Keyboard, [0x01, 0x00, 0x02, 0x05, 0x04]));
        Assert.Throws<RrrProtocolException>(() =>
            RrrStateCodec.Decode(RrrDeviceType.Mouse, [
                0x01, 0x20, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
                0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            ]));
        // Bits 14..15 (0xC000) restent réservés sur les manettes.
        Assert.Throws<RrrProtocolException>(() =>
            RrrStateCodec.Decode(RrrDeviceType.Ps5, [
                0x01, 0x40, 0x00, 0x00,
                0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
                0x00, 0x00,
            ]));
    }

    [Theory]
    [InlineData(RrrDeviceType.Xbox)]
    [InlineData(RrrDeviceType.Ps4)]
    [InlineData(RrrDeviceType.Ps5)]
    [InlineData(RrrDeviceType.ArcadeXbox)]
    [InlineData(RrrDeviceType.ArcadePs4)]
    public void DecodesNativeTouchpadMuteAndShareBitsForAllGamepadProfiles(RrrDeviceType deviceType)
    {
        ushort expectedButtons =
            RrrGamepadButtons.A |
            RrrGamepadButtons.Guide |
            RrrGamepadButtons.Touchpad |
            RrrGamepadButtons.Mute |
            RrrGamepadButtons.Share;
        RrrGamepadState gamepad = Assert.IsType<RrrGamepadState>(
            RrrStateCodec.Decode(deviceType, [
                0x01,
                (byte)(expectedButtons >> 8),
                (byte)(expectedButtons & 0xff),
                0x03,
                0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
                0x80, 0xff,
            ]));
        Assert.Equal(expectedButtons, gamepad.Buttons);
        Assert.Equal((byte)0x03, gamepad.Dpad);
        Assert.Equal((byte)0x80, gamepad.LeftTrigger);
        Assert.Equal((byte)0xff, gamepad.RightTrigger);
    }
}
