# Prototype J0 : lit l'etat des manettes XInput et affiche les valeurs.
# Usage : powershell.exe -NoProfile -ExecutionPolicy Bypass -File check_xinput.ps1
Add-Type @"
using System;
using System.Runtime.InteropServices;

public static class XInputCheck {
    [StructLayout(LayoutKind.Sequential)]
    public struct XINPUT_GAMEPAD {
        public ushort wButtons;
        public byte bLeftTrigger;
        public byte bRightTrigger;
        public short sThumbLX;
        public short sThumbLY;
        public short sThumbRX;
        public short sThumbRY;
    }
    [StructLayout(LayoutKind.Sequential)]
    public struct XINPUT_STATE {
        public uint dwPacketNumber;
        public XINPUT_GAMEPAD Gamepad;
    }
    [DllImport("xinput1_4.dll")]
    public static extern uint XInputGetState(uint dwUserIndex, out XINPUT_STATE pState);

    public static string Read(int index) {
        XINPUT_STATE st;
        uint r = XInputGetState((uint)index, out st);
        if (r != 0) return null;
        return string.Format("u={0} btns=0x{1:X4} lt={2} rt={3} LX={4} LY={5} RX={6} RY={7}",
            index, st.Gamepad.wButtons, st.Gamepad.bLeftTrigger, st.Gamepad.bRightTrigger,
            st.Gamepad.sThumbLX, st.Gamepad.sThumbLY, st.Gamepad.sThumbRX, st.Gamepad.sThumbRY);
    }
}
"@

for ($i = 0; $i -lt 20; $i++) {
    for ($u = 0; $u -lt 4; $u++) {
        $line = [XInputCheck]::Read($u)
        if ($line) { Write-Output $line }
    }
    Start-Sleep -Milliseconds 200
}
