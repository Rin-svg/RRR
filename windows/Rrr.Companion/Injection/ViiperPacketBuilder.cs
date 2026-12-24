using System.Buffers.Binary;
using Rrr.Companion.Protocol;

namespace Rrr.Companion.Injection;

/// <summary>
/// Construit les paquets binaires attendus par le flux de contrôle VIIPER.
/// Les champs sont little-endian, conformément aux documents VIIPER.
/// </summary>
public static class ViiperPacketBuilder
{
    public static string DeviceType(DeviceKind device) => device switch
    {
        DeviceKind.Xbox => "xbox360",
        DeviceKind.Ps4 => "dualshock4",
        DeviceKind.Ps5 => "dualsense",
        _ => throw new RrrProtocolException("unsupported gamepad device"),
    };

    public static byte[] Build(DeviceKind device, GamepadState state)
    {
        return device switch
        {
            DeviceKind.Xbox => BuildXbox360(state),
            DeviceKind.Ps4 => BuildDualShock4(state),
            DeviceKind.Ps5 => BuildDualSense(state),
            _ => throw new RrrProtocolException("unsupported gamepad device"),
        };
    }

    private static byte[] BuildXbox360(GamepadState state)
    {
        byte[] packet = new byte[20];
        uint buttons = 0;
        if ((state.Buttons & 0x0001) != 0) buttons |= 0x1000; // A
        if ((state.Buttons & 0x0002) != 0) buttons |= 0x2000; // B
        if ((state.Buttons & 0x0004) != 0) buttons |= 0x4000; // X
        if ((state.Buttons & 0x0008) != 0) buttons |= 0x8000; // Y
        if ((state.Buttons & 0x0010) != 0) buttons |= 0x0100; // LB
        if ((state.Buttons & 0x0020) != 0) buttons |= 0x0200; // RB
        if ((state.Buttons & 0x0040) != 0) buttons |= 0x0020; // Back
        if ((state.Buttons & 0x0080) != 0) buttons |= 0x0010; // Start
        if ((state.Buttons & 0x0100) != 0) buttons |= 0x0040; // LStick
        if ((state.Buttons & 0x0200) != 0) buttons |= 0x0080; // RStick
        if ((state.Buttons & 0x0400) != 0) buttons |= 0x0400; // Guide
        DpadToXbox(state.Dpad, ref buttons);

        BinaryPrimitives.WriteUInt32LittleEndian(packet.AsSpan(0, 4), buttons);
        packet[4] = state.LeftTrigger;
        packet[5] = state.RightTrigger;
        BinaryPrimitives.WriteInt16LittleEndian(packet.AsSpan(6, 2), state.LeftX);
        BinaryPrimitives.WriteInt16LittleEndian(packet.AsSpan(8, 2), state.LeftY);
        BinaryPrimitives.WriteInt16LittleEndian(packet.AsSpan(10, 2), state.RightX);
        BinaryPrimitives.WriteInt16LittleEndian(packet.AsSpan(12, 2), state.RightY);
        return packet;
    }

    private static void DpadToXbox(byte dpad, ref uint buttons)
    {
        switch (dpad)
        {
            case 1: case 2: case 8: buttons |= 0x0001; break;
        }
        switch (dpad)
        {
            case 3: case 4: case 5: buttons |= 0x0008; break;
        }
        switch (dpad)
        {
            case 5: case 6: case 7: buttons |= 0x0002; break;
        }
        switch (dpad)
        {
            case 1: case 8: case 7: buttons |= 0x0004; break;
        }
    }

    private static byte[] BuildDualShock4(GamepadState state)
    {
        byte[] packet = new byte[31];
        sbyte lx = ClampInt16ToInt8(state.LeftX);
        sbyte ly = ClampInt16ToInt8(state.LeftY);
        sbyte rx = ClampInt16ToInt8(state.RightX);
        sbyte ry = ClampInt16ToInt8(state.RightY);
        packet[0] = (byte)lx;
        packet[1] = (byte)ly;
        packet[2] = (byte)rx;
        packet[3] = (byte)ry;

        ushort buttons = 0;
        if ((state.Buttons & 0x0001) != 0) buttons |= 0x0020; // Cross (X→A)
        if ((state.Buttons & 0x0002) != 0) buttons |= 0x0040; // Circle (B)
        if ((state.Buttons & 0x0004) != 0) buttons |= 0x0010; // Square (X)
        if ((state.Buttons & 0x0008) != 0) buttons |= 0x0080; // Triangle (Y)
        if ((state.Buttons & 0x0010) != 0) buttons |= 0x0100; // L1
        if ((state.Buttons & 0x0020) != 0) buttons |= 0x0200; // R1
        if ((state.Buttons & 0x0040) != 0) buttons |= 0x1000; // Share
        if ((state.Buttons & 0x0080) != 0) buttons |= 0x2000; // Options
        if ((state.Buttons & 0x0100) != 0) buttons |= 0x4000; // L3
        if ((state.Buttons & 0x0200) != 0) buttons |= 0x8000; // R3
        if ((state.Buttons & 0x0400) != 0) buttons |= 0x0001; // PS

        BinaryPrimitives.WriteUInt16LittleEndian(packet.AsSpan(4, 2), buttons);
        packet[6] = DpadToDs4(state.Dpad);
        packet[7] = state.LeftTrigger;
        packet[8] = state.RightTrigger;
        // Touch and IMU remain zero.
        return packet;
    }

    private static byte[] BuildDualSense(GamepadState state)
    {
        byte[] packet = new byte[33];
        packet[0] = (byte)ClampInt16ToInt8(state.LeftX);
        packet[1] = (byte)ClampInt16ToInt8(state.LeftY);
        packet[2] = (byte)ClampInt16ToInt8(state.RightX);
        packet[3] = (byte)ClampInt16ToInt8(state.RightY);

        uint buttons = 0;
        if ((state.Buttons & 0x0001) != 0) buttons |= 0x00000020; // Cross
        if ((state.Buttons & 0x0002) != 0) buttons |= 0x00000040; // Circle
        if ((state.Buttons & 0x0004) != 0) buttons |= 0x00000010; // Square
        if ((state.Buttons & 0x0008) != 0) buttons |= 0x00000080; // Triangle
        if ((state.Buttons & 0x0010) != 0) buttons |= 0x00000100; // L1
        if ((state.Buttons & 0x0020) != 0) buttons |= 0x00000200; // R1
        if ((state.Buttons & 0x0040) != 0) buttons |= 0x00001000; // Create
        if ((state.Buttons & 0x0080) != 0) buttons |= 0x00002000; // Options
        if ((state.Buttons & 0x0100) != 0) buttons |= 0x00004000; // L3
        if ((state.Buttons & 0x0200) != 0) buttons |= 0x00008000; // R3
        if ((state.Buttons & 0x0400) != 0) buttons |= 0x00010000; // PS

        BinaryPrimitives.WriteUInt32LittleEndian(packet.AsSpan(4, 4), buttons);
        packet[8] = DpadToDs4(state.Dpad);
        packet[9] = state.LeftTrigger;
        packet[10] = state.RightTrigger;
        return packet;
    }

    private static byte DpadToDs4(byte dpad)
    {
        byte result = 0;
        switch (dpad)
        {
            case 1: case 8: case 7: result |= 0x01; break;
        }
        switch (dpad)
        {
            case 3: case 4: case 5: result |= 0x02; break;
        }
        switch (dpad)
        {
            case 5: case 6: case 7: result |= 0x04; break;
        }
        switch (dpad)
        {
            case 1: case 2: case 3: result |= 0x08; break;
        }
        return result;
    }

    private static sbyte ClampInt16ToInt8(short value)
    {
        int converted = value / 256;
        if (converted < -128) converted = -128;
        if (converted > 127) converted = 127;
        return (sbyte)converted;
    }
}
