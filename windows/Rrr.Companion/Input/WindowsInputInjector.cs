using System.ComponentModel;
using System.Runtime.InteropServices;
using Rrr.Companion.Protocol;

namespace Rrr.Companion.Input;

internal interface IRrrInputInjector
{
    void Apply(RrrKeyboardState state);
    void Apply(RrrMouseState state);
    void ReleaseAll();
}

internal interface IRrrGamepadInjector : IDisposable
{
    void Apply(RrrGamepadState state);
    void ReleaseAll();
}

internal sealed class WindowsInputInjector : IRrrInputInjector
{
    private const uint InputMouse = 0;
    private const uint InputKeyboard = 1;
    private const uint ExtendedKey = 0x0001;
    private const uint KeyUp = 0x0002;
    private const uint MouseMove = 0x0001;
    private const uint LeftDown = 0x0002;
    private const uint LeftUp = 0x0004;
    private const uint RightDown = 0x0008;
    private const uint RightUp = 0x0010;
    private const uint MiddleDown = 0x0020;
    private const uint MiddleUp = 0x0040;
    private const uint XDown = 0x0080;
    private const uint XUp = 0x0100;
    private const uint VerticalWheel = 0x0800;
    private const uint HorizontalWheel = 0x1000;

    private static readonly byte[] ModifierUsages = [0xe0, 0xe1, 0xe2, 0xe3, 0xe4, 0xe5, 0xe6, 0xe7];
    private readonly HashSet<ushort> _heldKeys = [];
    private byte _mouseButtons;
    private int _mouseX;
    private int _mouseY;
    private int _wheelVertical;
    private int _wheelHorizontal;

    public void Apply(RrrKeyboardState state)
    {
        HashSet<ushort> desired = [];
        for (int bit = 0; bit < ModifierUsages.Length; bit++)
        {
            if ((state.Modifiers & (1 << bit)) != 0)
            {
                desired.Add(ToVirtualKey(ModifierUsages[bit]));
            }
        }

        foreach (byte usage in state.Usages)
        {
            desired.Add(ToVirtualKey(usage));
        }

        List<INPUT> events = BuildKeyChanges(desired);
        Send(events);
        _heldKeys.Clear();
        _heldKeys.UnionWith(desired);
    }

    public void Apply(RrrMouseState state)
    {
        List<INPUT> events = [];
        AppendMouseButtonChanges(events, _mouseButtons, state.Buttons);
        AppendAxisDelta(events, state.X - (long)_mouseX, 0);
        AppendAxisDelta(events, state.Y - (long)_mouseY, 1);
        AppendWheelDelta(events, state.WheelVertical - (long)_wheelVertical, vertical: true);
        AppendWheelDelta(events, state.WheelHorizontal - (long)_wheelHorizontal, vertical: false);
        Send(events);

        _mouseButtons = state.Buttons;
        _mouseX = state.X;
        _mouseY = state.Y;
        _wheelVertical = state.WheelVertical;
        _wheelHorizontal = state.WheelHorizontal;
    }

    public void ReleaseAll()
    {
        List<INPUT> events = _heldKeys.Select(key => KeyboardInput(key, KeyUp)).ToList();
        AppendMouseButtonChanges(events, _mouseButtons, 0);
        Send(events);
        _heldKeys.Clear();
        _mouseButtons = 0;
        _mouseX = 0;
        _mouseY = 0;
        _wheelVertical = 0;
        _wheelHorizontal = 0;
    }

    private List<INPUT> BuildKeyChanges(HashSet<ushort> desired)
    {
        List<INPUT> events = [];
        foreach (ushort key in desired.Except(_heldKeys))
        {
            events.Add(KeyboardInput(key, 0));
        }

        foreach (ushort key in _heldKeys.Except(desired))
        {
            events.Add(KeyboardInput(key, KeyUp));
        }

        return events;
    }

    private static void AppendMouseButtonChanges(List<INPUT> events, byte previous, byte current)
    {
        ReadOnlySpan<(byte Mask, uint Down, uint Up, uint Data)> buttons =
        [
            (0x01, LeftDown, LeftUp, 0),
            (0x02, RightDown, RightUp, 0),
            (0x04, MiddleDown, MiddleUp, 0),
            (0x08, XDown, XUp, 1),
            (0x10, XDown, XUp, 2),
        ];
        foreach ((byte mask, uint down, uint up, uint data) in buttons)
        {
            bool wasPressed = (previous & mask) != 0;
            bool isPressed = (current & mask) != 0;
            if (wasPressed != isPressed)
            {
                events.Add(MouseInput(0, 0, data, isPressed ? down : up));
            }
        }
    }

    private static void AppendAxisDelta(List<INPUT> events, long delta, int axis)
    {
        while (delta != 0)
        {
            int step = (int)Math.Clamp(delta, int.MinValue, int.MaxValue);
            events.Add(MouseInput(axis == 0 ? step : 0, axis == 1 ? step : 0, 0, MouseMove));
            delta -= step;
        }
    }

    private static void AppendWheelDelta(List<INPUT> events, long delta, bool vertical)
    {
        while (delta != 0)
        {
            int step = (int)Math.Clamp(delta, int.MinValue, int.MaxValue);
            events.Add(MouseInput(0, 0, unchecked((uint)step), vertical ? VerticalWheel : HorizontalWheel));
            delta -= step;
        }
    }

    private void Send(List<INPUT> events)
    {
        if (events.Count == 0)
        {
            return;
        }

        INPUT[] inputs = events.ToArray();
        uint sent = SendInput((uint)inputs.Length, inputs, Marshal.SizeOf<INPUT>());
        if (sent != inputs.Length)
        {
            throw new Win32Exception(Marshal.GetLastWin32Error(), "Windows rejected one or more injected inputs");
        }
    }

    private static ushort ToVirtualKey(int usage)
    {
        if (usage is >= 0xe0 and <= 0xe7)
        {
            return usage switch
            {
                0xe0 => 0xa2,
                0xe1 => 0xa0,
                0xe2 => 0xa4,
                0xe3 => 0x5b,
                0xe4 => 0xa3,
                0xe5 => 0xa1,
                0xe6 => 0xa5,
                0xe7 => 0x5c,
                _ => throw new RrrProtocolException("unsupported keyboard modifier"),
            };
        }

        if (usage is >= 0x04 and <= 0x1d)
        {
            return (ushort)(0x41 + usage - 0x04);
        }

        if (usage is >= 0x1e and <= 0x26)
        {
            return (ushort)('1' + usage - 0x1e);
        }

        if (usage == 0x27)
        {
            return (ushort)'0';
        }

        if (usage is >= 0x3a and <= 0x45)
        {
            return (ushort)(0x70 + usage - 0x3a);
        }

        if (usage is >= 0x59 and <= 0x61)
        {
            return (ushort)(0x61 + usage - 0x59);
        }

        if (usage is >= 0x68 and <= 0x73)
        {
            return (ushort)(0x7c + usage - 0x68);
        }

        return usage switch
        {
            0x28 => 0x0d,
            0x29 => 0x1b,
            0x2a => 0x08,
            0x2b => 0x09,
            0x2c => 0x20,
            0x2d => 0xbd,
            0x2e => 0xbb,
            0x2f => 0xdb,
            0x30 => 0xdd,
            0x31 => 0xdc,
            0x32 => 0xe2,
            0x33 => 0xba,
            0x34 => 0xde,
            0x35 => 0xc0,
            0x36 => 0xbc,
            0x37 => 0xbe,
            0x38 => 0xbf,
            0x39 => 0x14,
            0x46 => 0x2c,
            0x47 => 0x91,
            0x48 => 0x13,
            0x49 => 0x2d,
            0x4a => 0x24,
            0x4b => 0x21,
            0x4c => 0x2e,
            0x4d => 0x23,
            0x4e => 0x22,
            0x4f => 0x27,
            0x50 => 0x25,
            0x51 => 0x28,
            0x52 => 0x26,
            0x53 => 0x90,
            0x54 => 0x6f,
            0x55 => 0x6a,
            0x56 => 0x6d,
            0x57 => 0x6b,
            0x58 => 0x0d,
            0x62 => 0x60,
            0x63 => 0x6e,
            0x64 => 0xe2,
            0x65 => 0x5d,
            _ => throw new RrrProtocolException("keyboard usage has no Windows key mapping"),
        };
    }

    private static INPUT KeyboardInput(ushort key, uint flags) =>
        new()
        {
            Type = InputKeyboard,
            Data = new INPUTUNION
            {
                Keyboard = new KEYBDINPUT
                {
                    VirtualKey = key,
                    Flags = flags | (IsExtendedKey(key) ? ExtendedKey : 0),
                },
            },
        };

    private static bool IsExtendedKey(ushort key) =>
        key is 0xa3 or 0xa5 or 0x5c or 0x2c or
            0x2d or 0x2e or 0x23 or 0x24 or 0x21 or 0x22 or
            0x25 or 0x26 or 0x27 or 0x28 or 0x6f or 0x5d;

    private static INPUT MouseInput(int x, int y, uint data, uint flags) =>
        new()
        {
            Type = InputMouse,
            Data = new INPUTUNION
            {
                Mouse = new MOUSEINPUT { X = x, Y = y, MouseData = data, Flags = flags },
            },
        };

    [DllImport("user32.dll", SetLastError = true)]
    private static extern uint SendInput(uint count, INPUT[] inputs, int inputSize);

    [StructLayout(LayoutKind.Sequential)]
    private struct INPUT
    {
        public uint Type;
        public INPUTUNION Data;
    }

    [StructLayout(LayoutKind.Explicit)]
    private struct INPUTUNION
    {
        [FieldOffset(0)]
        public MOUSEINPUT Mouse;

        [FieldOffset(0)]
        public KEYBDINPUT Keyboard;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct MOUSEINPUT
    {
        public int X;
        public int Y;
        public uint MouseData;
        public uint Flags;
        public uint Time;
        public UIntPtr ExtraInfo;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct KEYBDINPUT
    {
        public ushort VirtualKey;
        public ushort ScanCode;
        public uint Flags;
        public uint Time;
        public UIntPtr ExtraInfo;
    }
}
