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

    // ----- Sommation exacte des déplacements souris (cumuls) -----

    [Fact]
    public void CoalescedMouseSurvivorKeepsTheExactTotalPixelMovement()
    {
        // Positions cumulées depuis l'origine (0, 0) : le survivant doit porter la somme
        // exacte de tous les deltas des trames fusionnées — ni perte, ni doublon.
        RrrInputState[] states =
        [
            new RrrMouseState(Buttons: 0, X: 0, Y: 0, WheelVertical: 0, WheelHorizontal: 0),
            new RrrMouseState(Buttons: 0, X: 37, Y: -12, WheelVertical: 3, WheelHorizontal: 0),
            new RrrMouseState(Buttons: 0, X: 51, Y: -30, WheelVertical: 5, WheelHorizontal: 2),
        ];

        List<int> survivors = RrrStateCoalescer.SelectSurvivors(states);

        Assert.Equal([2], survivors);
        RrrMouseState merged = (RrrMouseState)states[survivors[^1]];
        RrrMouseState origin = (RrrMouseState)states[0];
        Assert.Equal(51 - 0, merged.X - origin.X);
        Assert.Equal(-30 - 0, merged.Y - origin.Y);
        Assert.Equal(5 - 0, merged.WheelVertical - origin.WheelVertical);
        Assert.Equal(2 - 0, merged.WheelHorizontal - origin.WheelHorizontal);
    }

    [Fact]
    public void CoalescedMouseSurvivorSaturatesByWrapAroundWithinProtocolBounds()
    {
        // Le repli modulo 2^32 du codec fait office de saturation : le cumul fusionné reste
        // toujours dans les bornes Int32 du protocole, même au passage du max au min.
        RrrInputState[] states =
        [
            new RrrMouseState(Buttons: 0, X: int.MaxValue - 5, Y: int.MinValue + 5, WheelVertical: 0, WheelHorizontal: 0),
            new RrrMouseState(Buttons: 0, X: int.MinValue + 2, Y: int.MaxValue - 3, WheelVertical: 0, WheelHorizontal: 0),
        ];

        List<int> survivors = RrrStateCoalescer.SelectSurvivors(states);

        Assert.Equal([1], survivors);
        RrrMouseState merged = (RrrMouseState)states[survivors[^1]];
        Assert.InRange(merged.X, int.MinValue, int.MaxValue);
        Assert.InRange(merged.Y, int.MinValue, int.MaxValue);
        // Cumul fusionné = origine + delta réel, replié modulo 2^32 : ici8 pixels de plus
        // au-delà de Int32.MaxValue retombent proprement à Int32.MinValue + 2.
        long wrapped = ((long)merged.X - (int.MaxValue - 5)) % (1L << 32);
        if (wrapped < 0)
        {
            wrapped += 1L << 32;
        }

        Assert.Equal(8L, wrapped);
    }

    // ----- Découpe des grands bonds souris (lissage des rafales RFCOMM) -----

    [Theory]
    [InlineData(10, 5)]
    [InlineData(16, 0)]
    [InlineData(0, -16)]
    [InlineData(-8, 8)]
    public void SmallMouseMovesAreNotSplit(int dx, int dy)
    {
        Assert.False(RrrMouseSmoothing.RequiresSplit(dx, dy));
        Assert.Equal((dx, dy), Assert.Single(RrrMouseSmoothing.SplitDelta(dx, dy)));
    }

    [Theory]
    [InlineData(40, 0, 3)]
    [InlineData(17, 0, 2)]
    [InlineData(100, 100, 4)]
    [InlineData(-60, 20, 4)]
    [InlineData(-17, -1, 2)]
    public void LargeMouseMovesSplitIntoTwoToFourSteps(int dx, int dy, int expectedSteps)
    {
        Assert.True(RrrMouseSmoothing.RequiresSplit(dx, dy));
        IReadOnlyList<(int Dx, int Dy)> steps = RrrMouseSmoothing.SplitDelta(dx, dy);

        Assert.Equal(expectedSteps, steps.Count);
        Assert.InRange(steps.Count, 2, RrrMouseSmoothing.MaxSteps);
    }

    [Theory]
    [InlineData(40, 0)]
    [InlineData(17, -3)]
    [InlineData(100, 100)]
    [InlineData(-75, 33)]
    [InlineData(200, -200)]
    [InlineData(int.MaxValue, int.MinValue)]
    [InlineData(int.MinValue, int.MinValue)]
    public void SplitSubStepsAlwaysSumToTheExactOriginalDelta(int dx, int dy)
    {
        IReadOnlyList<(int Dx, int Dy)> steps = RrrMouseSmoothing.SplitDelta(dx, dy);

        long totalX = steps.Sum(step => (long)step.Dx);
        long totalY = steps.Sum(step => (long)step.Dy);
        Assert.Equal(dx, totalX);
        Assert.Equal(dy, totalY);
    }

    [Fact]
    public void SplitSubStepsAreNearlyEqualWithTheRemainderSpreadAcrossTheSteps()
    {
        IReadOnlyList<(int Dx, int Dy)> steps = RrrMouseSmoothing.SplitDelta(101, -37);

        Assert.Equal(4, steps.Count);
        // Sur chaque axe, les sous-pas varient d'au plus un pixel : le reste entier est
        // réparti sur les pas, jamais jeté ni concentré en un seul grand bond.
        int[] magnitudesX = steps.Select(step => Math.Abs(step.Dx)).ToArray();
        int[] magnitudesY = steps.Select(step => Math.Abs(step.Dy)).ToArray();
        Assert.True(magnitudesX.Max() - magnitudesX.Min() <= 1);
        Assert.True(magnitudesY.Max() - magnitudesY.Min() <= 1);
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
