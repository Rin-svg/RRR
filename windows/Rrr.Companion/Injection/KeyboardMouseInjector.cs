using System.ComponentModel;
using System.Runtime.InteropServices;
using Rrr.Companion.Protocol;

namespace Rrr.Companion.Injection;

internal interface IWin32InputSender
{
    void Send(INPUT[] inputs);
}

internal sealed class Win32InputSender : IWin32InputSender
{
    public void Send(INPUT[] inputs)
    {
        if (inputs.Length == 0)
        {
            return;
        }

        int sent = SendInput((uint)inputs.Length, inputs, Marshal.SizeOf<INPUT>());
        if (sent != inputs.Length)
        {
            throw new Win32Exception(Marshal.GetLastWin32Error());
        }
    }

    [DllImport("user32.dll", SetLastError = true)]
    private static extern int SendInput(uint nInputs, [MarshalAs(UnmanagedType.LPArray)] INPUT[] pInputs, int cbSize);
}

/// <summary>
/// Injecte clavier et souris avec SendInput. Les deltas souris sont calculés à partir des positions cumulées reçues.
/// </summary>
public sealed class KeyboardMouseInjector
{
    private const uint InputKeyboard = 1;
    private const uint InputMouse = 0;
    private const uint KeyeventfScancode = 0x0008;
    private const uint KeyeventfExtendedKey = 0x0001;
    private const uint KeyeventfKeyup = 0x0002;
    private const uint MouseeventfMove = 0x0001;
    private const uint MouseeventfLeftdown = 0x0002;
    private const uint MouseeventfLeftup = 0x0004;
    private const uint MouseeventfRightdown = 0x0008;
    private const uint MouseeventfRightup = 0x0010;
    private const uint MouseeventfMiddledown = 0x0020;
    private const uint MouseeventfMiddleup = 0x0040;
    private const uint MouseeventfXdown = 0x0080;
    private const uint MouseeventfXup = 0x0100;
    private const uint MouseeventfWheel = 0x0800;
    private const uint MouseeventfHwheel = 0x1000;

    private readonly IWin32InputSender _sender;
    private readonly HashSet<byte> _pressedUsages = new();
    private byte _mouseButtons;
    private int _lastMouseX;
    private int _lastMouseY;
    private int _lastMouseWheelVertical;
    private int _lastMouseWheelHorizontal;

    internal KeyboardMouseInjector(IWin32InputSender? sender = null)
    {
        _sender = sender ?? new Win32InputSender();
    }

    public void ApplyKeyboard(KeyboardState state)
    {
        HashSet<byte> desired = new(state.Usages);
        for (int bit = 0; bit < 8; bit++)
        {
            if ((state.Modifiers & (1 << bit)) != 0)
            {
                desired.Add((byte)(0xE0 + bit));
            }
        }

        var inputs = new List<INPUT>();

        foreach (byte usage in _pressedUsages.Except(desired).OrderBy(x => x))
        {
            if (HidKeyboardScanCodes.TryGet(usage, out ushort scan, out bool extended))
            {
                inputs.Add(KeyUp(scan, extended));
            }
        }

        foreach (byte usage in desired.Except(_pressedUsages).OrderBy(x => x))
        {
            if (HidKeyboardScanCodes.TryGet(usage, out ushort scan, out bool extended))
            {
                inputs.Add(KeyDown(scan, extended));
            }
        }

        _pressedUsages.Clear();
        foreach (byte usage in desired)
        {
            _pressedUsages.Add(usage);
        }

        if (inputs.Count > 0)
        {
            _sender.Send(inputs.ToArray());
        }
    }

    public void ApplyMouse(MouseState state)
    {
        int dx = state.X - _lastMouseX;
        int dy = state.Y - _lastMouseY;
        int wheelVertical = state.WheelVertical - _lastMouseWheelVertical;
        int wheelHorizontal = state.WheelHorizontal - _lastMouseWheelHorizontal;

        var inputs = new List<INPUT>();

        if (dx != 0 || dy != 0)
        {
            inputs.Add(Mouse(MouseeventfMove, dx, dy, 0));
        }

        if (wheelVertical != 0)
        {
            inputs.Add(Mouse(MouseeventfWheel, 0, 0, (uint)wheelVertical));
        }

        if (wheelHorizontal != 0)
        {
            inputs.Add(Mouse(MouseeventfHwheel, 0, 0, (uint)wheelHorizontal));
        }

        for (int bit = 0; bit < 5; bit++)
        {
            bool desired = (state.Buttons & (1 << bit)) != 0;
            bool pressed = (_mouseButtons & (1 << bit)) != 0;
            if (desired == pressed)
            {
                continue;
            }

            uint flags = bit switch
            {
                0 => desired ? MouseeventfLeftdown : MouseeventfLeftup,
                1 => desired ? MouseeventfRightdown : MouseeventfRightup,
                2 => desired ? MouseeventfMiddledown : MouseeventfMiddleup,
                3 => desired ? MouseeventfXdown : MouseeventfXup,
                4 => desired ? MouseeventfXdown : MouseeventfXup,
                _ => 0,
            };
            uint data = bit >= 3 ? (uint)(bit - 2) : 0;
            inputs.Add(Mouse(flags, 0, 0, data));
        }

        _mouseButtons = state.Buttons;
        _lastMouseX = state.X;
        _lastMouseY = state.Y;
        _lastMouseWheelVertical = state.WheelVertical;
        _lastMouseWheelHorizontal = state.WheelHorizontal;

        if (inputs.Count > 0)
        {
            _sender.Send(inputs.ToArray());
        }
    }

    public void ReleaseAll()
    {
        var inputs = new List<INPUT>();
        foreach (byte usage in _pressedUsages.OrderBy(x => x))
        {
            if (HidKeyboardScanCodes.TryGet(usage, out ushort scan, out bool extended))
            {
                inputs.Add(KeyUp(scan, extended));
            }
        }

        for (int bit = 0; bit < 5; bit++)
        {
            if ((_mouseButtons & (1 << bit)) != 0)
            {
                uint flags = bit switch
                {
                    0 => MouseeventfLeftup,
                    1 => MouseeventfRightup,
                    2 => MouseeventfMiddleup,
                    _ => MouseeventfXup,
                };
                uint data = bit >= 3 ? (uint)(bit - 2) : 0;
                inputs.Add(Mouse(flags, 0, 0, data));
            }
        }

        if (inputs.Count > 0)
        {
            _sender.Send(inputs.ToArray());
        }

        _pressedUsages.Clear();
        _mouseButtons = 0;
        _lastMouseX = 0;
        _lastMouseY = 0;
        _lastMouseWheelVertical = 0;
        _lastMouseWheelHorizontal = 0;
    }

    private static INPUT KeyDown(ushort scan, bool extended) =>
        new()
        {
            Type = InputKeyboard,
            U = new InputUnion
            {
                Ki = new KeybdInput
                {
                    Scan = scan,
                    Flags = KeyeventfScancode | (extended ? KeyeventfExtendedKey : 0),
                },
            },
        };

    private static INPUT KeyUp(ushort scan, bool extended) =>
        new()
        {
            Type = InputKeyboard,
            U = new InputUnion
            {
                Ki = new KeybdInput
                {
                    Scan = scan,
                    Flags = KeyeventfScancode | KeyeventfKeyup | (extended ? KeyeventfExtendedKey : 0),
                },
            },
        };

    private static INPUT Mouse(uint flags, int x, int y, uint data) =>
        new()
        {
            Type = InputMouse,
            U = new InputUnion
            {
                Mi = new MouseInput
                {
                    Dx = x,
                    Dy = y,
                    MouseData = data,
                    Flags = flags,
                },
            },
        };
}

[StructLayout(LayoutKind.Sequential)]
internal struct INPUT
{
    public uint Type;
    public InputUnion U;
}

[StructLayout(LayoutKind.Explicit)]
internal struct InputUnion
{
    [FieldOffset(0)] public MouseInput Mi;
    [FieldOffset(0)] public KeybdInput Ki;
}

[StructLayout(LayoutKind.Sequential)]
internal struct MouseInput
{
    public int Dx;
    public int Dy;
    public uint MouseData;
    public uint Flags;
    public uint Time;
    public nuint ExtraInfo;
}

[StructLayout(LayoutKind.Sequential)]
internal struct KeybdInput
{
    public ushort Scan;
    public ushort Vk;
    public uint Flags;
    public uint Time;
    public nuint ExtraInfo;
}
