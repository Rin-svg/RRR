using Rrr.Companion.Protocol;

namespace Rrr.Companion.Injection;

public interface IInputInjector : IDisposable
{
    void Open(DeviceKind device);
    void Apply(DeviceKind device, InputState state);
    void ReleaseAll();
    void Close();
}

public sealed class CompanionInputInjector : IInputInjector
{
    private readonly KeyboardMouseInjector _keyboardMouse;
    private readonly ViiperGamepadInjector _gamepad;
    private DeviceKind? _openDevice;

    public CompanionInputInjector(
        KeyboardMouseInjector? keyboardMouse = null,
        ViiperGamepadInjector? gamepad = null)
    {
        _keyboardMouse = keyboardMouse ?? new KeyboardMouseInjector();
        _gamepad = gamepad ?? new ViiperGamepadInjector();
    }

    public void Open(DeviceKind device)
    {
        _openDevice = device;
        if (DeviceKinds.IsGamepad(device))
        {
            _gamepad.Open(device);
        }
    }

    public void Apply(DeviceKind device, InputState state)
    {
        if (_openDevice != device)
        {
            throw new RrrProtocolException("device does not match OPEN");
        }

        if (device is DeviceKind.Keyboard && state is KeyboardState keyboard)
        {
            _keyboardMouse.ApplyKeyboard(keyboard);
        }
        else if (device is DeviceKind.Mouse && state is MouseState mouse)
        {
            _keyboardMouse.ApplyMouse(mouse);
        }
        else if (DeviceKinds.IsGamepad(device) && state is GamepadState gamepad)
        {
            _gamepad.Apply(gamepad);
        }
        else
        {
            throw new RrrProtocolException("invalid input state for device");
        }
    }

    public void ReleaseAll()
    {
        _keyboardMouse.ReleaseAll();
        _gamepad.ReleaseAll();
    }

    public void Close()
    {
        _keyboardMouse.ReleaseAll();
        _gamepad.Close();
        _openDevice = null;
    }

    public void Dispose() => Close();
}
