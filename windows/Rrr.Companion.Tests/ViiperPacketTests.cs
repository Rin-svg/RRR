using Rrr.Companion.Injection;
using Rrr.Companion.Protocol;
using Xunit;

namespace Rrr.Companion.Tests;

public sealed class ViiperPacketTests
{
    [Fact]
    public void XboxPacketHasExpectedSizeAndButtonMapping()
    {
        byte[] packet = ViiperPacketBuilder.Build(
            DeviceKind.Xbox,
            new GamepadState(0x0001, 1, 0, 0, 0, 0, 0, 0));

        Assert.Equal(20, packet.Length);
        Assert.Equal(0x00, packet[4]);
        Assert.Equal(0x00, packet[5]);
    }

    [Fact]
    public void DualSensePacketHasExpectedSize()
    {
        byte[] packet = ViiperPacketBuilder.Build(
            DeviceKind.Ps5,
            new GamepadState(0x0400, 5, -32768, 32767, 0, 0, 255, 0));

        Assert.Equal(33, packet.Length);
    }

    [Fact]
    public void DualShock4PacketHasExpectedSize()
    {
        byte[] packet = ViiperPacketBuilder.Build(
            DeviceKind.Ps4,
            new GamepadState(0, 0, 1000, -1000, 0, 0, 0, 0));

        Assert.Equal(31, packet.Length);
    }
}
