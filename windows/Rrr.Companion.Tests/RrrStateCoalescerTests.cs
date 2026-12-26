using Rrr.Companion.Protocol;
using Xunit;

namespace Rrr.Companion.Tests;

/// <summary>
/// Conflation des rafales STATE RFCOMM : le plus récent gagne pour les axes analogiques,
/// chaque transition discrète reste appliquée dans l'ordre.
/// </summary>
public sealed class RrrStateCoalescerTests
{
    [Fact]
    public void SingleStateIsItsOwnSurvivor()
    {
        RrrGamepadState only = Gamepad(buttons: 1, dpad: 0, leftX: 100);

        List<int> survivors = RrrStateCoalescer.SelectSurvivors([only]);

        Assert.Equal([0], survivors);
    }

    [Fact]
    public void ConsecutiveGamepadAnalogStatesCollapseToTheLatest()
    {
        RrrInputState[] states =
        [
            Gamepad(buttons: 1, dpad: 0, leftX: 100),
            Gamepad(buttons: 1, dpad: 0, leftX: 200),
            Gamepad(buttons: 1, dpad: 0, leftX: 300),
        ];

        List<int> survivors = RrrStateCoalescer.SelectSurvivors(states);

        Assert.Equal([2], survivors);
    }

    [Fact]
    public void GamepadButtonPressAndReleaseBothSurviveInOrder()
    {
        RrrInputState[] states =
        [
            Gamepad(buttons: 0, dpad: 0, leftX: 0),
            Gamepad(buttons: 1, dpad: 0, leftX: 50),
            Gamepad(buttons: 1, dpad: 0, leftX: 80),
            Gamepad(buttons: 0, dpad: 0, leftX: 90),
            Gamepad(buttons: 0, dpad: 0, leftX: 120),
        ];

        List<int> survivors = RrrStateCoalescer.SelectSurvivors(states);

        // L'état neutre initial reste, l'appui survit avec l'analogique le plus récent de son
        // groupe, le relâchement idem : les deux transitions discrètes s'appliquent dans leur
        // ordre exact, sans jamais rejouer les anciennes positions de stick.
        Assert.Equal([0, 2, 4], survivors);
    }

    [Fact]
    public void GamepadDpadTransitionIsNeverCoalesced()
    {
        RrrInputState[] states =
        [
            Gamepad(buttons: 0, dpad: 0, leftX: 10),
            Gamepad(buttons: 0, dpad: 1, leftX: 20),
            Gamepad(buttons: 0, dpad: 1, leftX: 30),
        ];

        List<int> survivors = RrrStateCoalescer.SelectSurvivors(states);

        Assert.Equal([0, 2], survivors);
    }

    [Fact]
    public void MouseMovementCollapsesToTheLatestWhileButtonsAreEqual()
    {
        RrrInputState[] states =
        [
            new RrrMouseState(Buttons: 0, X: 100, Y: 10, WheelVertical: 0, WheelHorizontal: 0),
            new RrrMouseState(Buttons: 0, X: 150, Y: 20, WheelVertical: 0, WheelHorizontal: 0),
            new RrrMouseState(Buttons: 0, X: 220, Y: 35, WheelVertical: 0, WheelHorizontal: 0),
        ];

        List<int> survivors = RrrStateCoalescer.SelectSurvivors(states);

        Assert.Equal([2], survivors);
    }

    [Fact]
    public void MouseButtonTransitionIsNeverCoalesced()
    {
        RrrInputState[] states =
        [
            new RrrMouseState(Buttons: 0, X: 100, Y: 10, WheelVertical: 0, WheelHorizontal: 0),
            new RrrMouseState(Buttons: 1, X: 120, Y: 15, WheelVertical: 0, WheelHorizontal: 0),
            new RrrMouseState(Buttons: 1, X: 160, Y: 25, WheelVertical: 0, WheelHorizontal: 0),
            new RrrMouseState(Buttons: 0, X: 170, Y: 30, WheelVertical: 0, WheelHorizontal: 0),
        ];

        List<int> survivors = RrrStateCoalescer.SelectSurvivors(states);

        Assert.Equal([0, 2, 3], survivors);
    }

    [Fact]
    public void KeyboardStatesAreNeverCoalesced()
    {
        RrrInputState[] states =
        [
            new RrrKeyboardState(Modifiers: 0, Usages: [0x04]),
            new RrrKeyboardState(Modifiers: 0, Usages: [0x04]),
            new RrrKeyboardState(Modifiers: 0, Usages: []),
        ];

        List<int> survivors = RrrStateCoalescer.SelectSurvivors(states);

        Assert.Equal([0, 1, 2], survivors);
    }

    [Fact]
    public void UnicodeStatesAreNeverCoalesced()
    {
        RrrInputState[] states = [new RrrUnicodeState("a"), new RrrUnicodeState("a")];

        List<int> survivors = RrrStateCoalescer.SelectSurvivors(states);

        Assert.Equal([0, 1], survivors);
    }

    [Fact]
    public void StatesOfDifferentTypesNeverCoalesce()
    {
        RrrInputState[] states =
        [
            new RrrKeyboardState(Modifiers: 0, Usages: [0x04]),
            new RrrMouseState(Buttons: 0, X: 10, Y: 10, WheelVertical: 0, WheelHorizontal: 0),
        ];

        List<int> survivors = RrrStateCoalescer.SelectSurvivors(states);

        Assert.Equal([0, 1], survivors);
    }

    [Fact]
    public void EmptyBurstHasNoSurvivors()
    {
        List<int> survivors = RrrStateCoalescer.SelectSurvivors([]);

        Assert.Empty(survivors);
    }

    private static RrrGamepadState Gamepad(ushort buttons, byte dpad, short leftX) =>
        new(
            Buttons: buttons,
            Dpad: dpad,
            LeftX: leftX,
            LeftY: 0,
            RightX: 0,
            RightY: 0,
            LeftTrigger: 0,
            RightTrigger: 0);
}
