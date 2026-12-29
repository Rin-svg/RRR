using Rrr.Companion.Input;
using Rrr.Companion.Protocol;
using Xunit;

namespace Rrr.Companion.Tests;

public sealed class WindowsInputInjectorTests
{
    [Fact]
    public void ModifierBitOrderMatchesAndroidHidBitmap()
    {
        // Ordre des bits HID : Ctrl G, Maj G, Alt G, Win G, Ctrl D, Maj D, AltGr, Win D.
        (int Usage, ushort Vk, bool Extended)[] expected =
        [
            (0xe0, 0xa2, false),
            (0xe1, 0xa0, false),
            (0xe2, 0xa4, false),
            (0xe3, 0x5b, true),
            (0xe4, 0xa3, true),
            (0xe5, 0xa1, false),
            (0xe6, 0xa5, true),
            (0xe7, 0x5c, true),
        ];

        foreach ((int usage, ushort vk, bool extended) in expected)
        {
            VirtualKey mapped = WindowsInputInjector.MapUsage(usage);
            Assert.Equal(vk, mapped.Code);
            Assert.Equal(extended, mapped.Extended);
            Assert.Equal(vk, WindowsInputInjector.ToVirtualKey(usage));
        }
    }

    [Fact]
    public void QwertyAndAzertyPunctuationUsagesMapToExpectedVirtualKeys()
    {
        Assert.Equal(0x41, WindowsInputInjector.ToVirtualKey(0x04)); // A
        Assert.Equal(0x5a, WindowsInputInjector.ToVirtualKey(0x1d)); // Z
        Assert.Equal('1', WindowsInputInjector.ToVirtualKey(0x1e));
        Assert.Equal('0', WindowsInputInjector.ToVirtualKey(0x27));
        Assert.Equal(0xbd, WindowsInputInjector.ToVirtualKey(0x2d)); // - _
        Assert.Equal(0xbb, WindowsInputInjector.ToVirtualKey(0x2e)); // = +
        Assert.Equal(0xdb, WindowsInputInjector.ToVirtualKey(0x2f)); // [ {
        Assert.Equal(0xdd, WindowsInputInjector.ToVirtualKey(0x30)); // ] }
        Assert.Equal(0xdc, WindowsInputInjector.ToVirtualKey(0x31)); // \ |
        Assert.Equal(0xe2, WindowsInputInjector.ToVirtualKey(0x32)); // Non-US # ~
        Assert.Equal(0xba, WindowsInputInjector.ToVirtualKey(0x33)); // ; :
        Assert.Equal(0xde, WindowsInputInjector.ToVirtualKey(0x34)); // ' "
        Assert.Equal(0xc0, WindowsInputInjector.ToVirtualKey(0x35)); // ` ~ / ²
        Assert.Equal(0xbc, WindowsInputInjector.ToVirtualKey(0x36)); // , <
        Assert.Equal(0xbe, WindowsInputInjector.ToVirtualKey(0x37)); // . >
        Assert.Equal(0xbf, WindowsInputInjector.ToVirtualKey(0x38)); // / ?
        Assert.Equal(0xe2, WindowsInputInjector.ToVirtualKey(0x64)); // Non-US \ | / AZERTY < >
    }

    [Fact]
    public void FunctionKeysLockKeysAndNavigationAreMapped()
    {
        Assert.Equal(0x70, WindowsInputInjector.ToVirtualKey(0x3a)); // F1
        Assert.Equal(0x7b, WindowsInputInjector.ToVirtualKey(0x45)); // F12
        Assert.Equal(0x7c, WindowsInputInjector.ToVirtualKey(0x68)); // F13
        Assert.Equal(0x87, WindowsInputInjector.ToVirtualKey(0x73)); // F24
        Assert.Equal(0x14, WindowsInputInjector.ToVirtualKey(0x39)); // Caps Lock
        Assert.Equal(0x2c, WindowsInputInjector.ToVirtualKey(0x46)); // Print Screen
        Assert.Equal(0x91, WindowsInputInjector.ToVirtualKey(0x47)); // Scroll Lock
        Assert.Equal(0x13, WindowsInputInjector.ToVirtualKey(0x48)); // Pause
        Assert.Equal(0x90, WindowsInputInjector.ToVirtualKey(0x53)); // Num Lock
        Assert.True(WindowsInputInjector.MapUsage(0x46).Extended);
        Assert.False(WindowsInputInjector.MapUsage(0x47).Extended);
        Assert.False(WindowsInputInjector.MapUsage(0x48).Extended);
        Assert.False(WindowsInputInjector.MapUsage(0x53).Extended);
        Assert.True(WindowsInputInjector.MapUsage(0x4f).Extended); // Right arrow
        Assert.True(WindowsInputInjector.MapUsage(0x4c).Extended); // Delete
    }

    [Fact]
    public void NumpadEnterHasWindowsExtendedFlagWhileMainEnterDoesNot()
    {
        VirtualKey mainEnter = WindowsInputInjector.MapUsage(0x28);
        VirtualKey numpadEnter = WindowsInputInjector.MapUsage(0x58);

        Assert.Equal(0x0d, mainEnter.Code);
        Assert.False(mainEnter.Extended);
        Assert.Equal(0x0d, numpadEnter.Code);
        Assert.True(numpadEnter.Extended);
        Assert.Equal(0x6f, WindowsInputInjector.ToVirtualKey(0x54));
        Assert.True(WindowsInputInjector.MapUsage(0x54).Extended);
        Assert.Equal(0x60, WindowsInputInjector.ToVirtualKey(0x62));
        Assert.Equal(0x6e, WindowsInputInjector.ToVirtualKey(0x63));
    }

    [Fact]
    public void BuildKeyChangesReleasesStaleKeysBeforePressingNewOnes()
    {
        VirtualKey shift = WindowsInputInjector.MapUsage(0xe1);
        VirtualKey a = WindowsInputInjector.MapUsage(0x04);
        VirtualKey b = WindowsInputInjector.MapUsage(0x05);

        List<WindowsInputInjector.INPUT> events = WindowsInputInjector.BuildKeyChanges(
            [b],
            [shift, a]);

        Assert.Equal(3, events.Count);
        Assert.Equal(new ushort[] { a.Scan, shift.Scan },
            events.Take(2).Select(e => e.Data.Keyboard.ScanCode).Order());
        Assert.All(events.Take(2), e => Assert.Equal(0x000au, e.Data.Keyboard.Flags)); // KEYEVENTF_KEYUP | SCANCODE
        Assert.Equal(0x0008u, events[2].Data.Keyboard.Flags); // KEYDOWN pour B, après les relâchements
        Assert.Equal(b.Scan, events[2].Data.Keyboard.ScanCode);

        List<WindowsInputInjector.INPUT> presses = WindowsInputInjector.BuildKeyChanges([b], []);
        Assert.Single(presses);
        Assert.Equal(0x0008u, presses[0].Data.Keyboard.Flags);
        Assert.Equal(0, presses[0].Data.Keyboard.VirtualKey);
        Assert.Equal(b.Scan, presses[0].Data.Keyboard.ScanCode);
    }

    [Fact]
    public void CapsLockPulseProducesDownThenUpEvents()
    {
        VirtualKey caps = WindowsInputInjector.MapUsage(0x39);
        List<WindowsInputInjector.INPUT> down = WindowsInputInjector.BuildKeyChanges([caps], []);
        List<WindowsInputInjector.INPUT> up = WindowsInputInjector.BuildKeyChanges([], [caps]);

        Assert.Single(down);
        Assert.Equal(0, down[0].Data.Keyboard.VirtualKey);
        Assert.Equal(0x3a, down[0].Data.Keyboard.ScanCode);
        Assert.Equal(0x0008u, down[0].Data.Keyboard.Flags);
        Assert.Single(up);
        Assert.Equal(0, up[0].Data.Keyboard.VirtualKey);
        Assert.Equal(0x3a, up[0].Data.Keyboard.ScanCode);
        Assert.Equal(0x000au, up[0].Data.Keyboard.Flags);
    }

    [Fact]
    public void PhysicalScanCodesMatchHidLayoutsAndExtendedKeys()
    {
        // Positions physiques : Q = 0x10 ('a' en AZERTY FR), W = 0x11 ('z'),
        // 2 = 0x03 ('é'), ' = 0x28 ('ù'), ` = 0x29 ('²').
        Assert.Equal(0x10, WindowsInputInjector.MapUsage(0x14).Scan); // Q
        Assert.Equal(0x11, WindowsInputInjector.MapUsage(0x1a).Scan); // W
        Assert.Equal(0x13, WindowsInputInjector.MapUsage(0x15).Scan); // R
        Assert.Equal(0x02, WindowsInputInjector.MapUsage(0x1e).Scan); // 1
        Assert.Equal(0x03, WindowsInputInjector.MapUsage(0x1f).Scan); // 2 = 'é' en AZERTY
        Assert.Equal(0x28, WindowsInputInjector.MapUsage(0x34).Scan);
        Assert.Equal(0x29, WindowsInputInjector.MapUsage(0x35).Scan);
        Assert.Equal(0x1c, WindowsInputInjector.MapUsage(0x28).Scan);
        Assert.Equal(0x3a, WindowsInputInjector.MapUsage(0x39).Scan);
        Assert.Equal(0x38, WindowsInputInjector.MapUsage(0xe2).Scan); // Alt gauche
        Assert.Equal(0x38, WindowsInputInjector.MapUsage(0xe6).Scan); // AltGr
        Assert.True(WindowsInputInjector.MapUsage(0xe6).Extended);
        Assert.False(WindowsInputInjector.MapUsage(0xe2).Extended);
        Assert.True(WindowsInputInjector.MapUsage(0x32).Extended); // Non-US # ~
        Assert.True(WindowsInputInjector.MapUsage(0x64).Extended); // Non-US \ | (AZERTY < >)

        // Pause nécessite le préfixe E1 : injectée par VK, pas par scan simple.
        VirtualKey pause = WindowsInputInjector.MapUsage(0x48);
        Assert.Equal(0, pause.Scan);
        List<WindowsInputInjector.INPUT> down = WindowsInputInjector.BuildKeyChanges([pause], []);
        Assert.Equal(0x13, down[0].Data.Keyboard.VirtualKey);
        Assert.Equal(0u, down[0].Data.Keyboard.Flags);
    }

    [Fact]
    public void UnicodeTextEventsUseKeyEventUnicodeAndZeroVirtualKey()
    {
        List<WindowsInputInjector.INPUT> events = WindowsInputInjector.BuildUnicodeTextEvents("aé€");
        Assert.Equal(6, events.Count);
        char[] expected = ['a', 'é', '€'];
        for (int i = 0; i < expected.Length; i++)
        {
            WindowsInputInjector.INPUT down = events[i * 2];
            WindowsInputInjector.INPUT up = events[i * 2 + 1];
            Assert.Equal(0, down.Data.Keyboard.VirtualKey);
            Assert.Equal(expected[i], down.Data.Keyboard.ScanCode);
            Assert.Equal(0x0004u, down.Data.Keyboard.Flags); // KEYEVENTF_UNICODE
            Assert.Equal(0, up.Data.Keyboard.VirtualKey);
            Assert.Equal(expected[i], up.Data.Keyboard.ScanCode);
            Assert.Equal(0x0006u, up.Data.Keyboard.Flags); // KEYEVENTF_UNICODE | KEYEVENTF_KEYUP
        }
    }

    [Fact]
    public void WheelDeltaScalesByWindowsWheelDeltaWithSaturation()
    {
        Assert.Equal(120, WindowsInputInjector.ScaleWheelDelta(1));
        Assert.Equal(-240, WindowsInputInjector.ScaleWheelDelta(-2));
        Assert.Equal(0, WindowsInputInjector.ScaleWheelDelta(0));
        Assert.Equal(int.MaxValue, WindowsInputInjector.ScaleWheelDelta(int.MaxValue));
        Assert.Equal(int.MinValue, WindowsInputInjector.ScaleWheelDelta(int.MinValue));
    }

    [Fact]
    public void UnsupportedUsageIsRejected()
    {
        Assert.Throws<RrrProtocolException>(() => WindowsInputInjector.MapUsage(0xff));
    }

    [Fact]
    public void RfcommMouseSmootherCapsSpeedAndPreservesExactRemainder()
    {
        RfcommMouseSmoother smoother = new(maxPixelsPerMs: 7);
        smoother.Enqueue(103, -47);

        long totalX = 0;
        long totalY = 0;
        int steps = 0;
        while (smoother.HasPending)
        {
            (int dx, int dy) = smoother.DrainStep(elapsedMs: 1);
            Assert.InRange(Math.Abs(dx) + Math.Abs(dy), 1, 7);
            totalX += dx;
            totalY += dy;
            steps++;
        }

        Assert.True(steps > 1);
        Assert.Equal(103, totalX);
        Assert.Equal(-47, totalY);
    }

    [Fact]
    public void MouseInjectorResyncsOnFirstFrameAndOnResetToZero()
    {
        List<WindowsInputInjector.INPUT> emitted = [];
        using WindowsInputInjector injector = new(
            (buffer, count) =>
            {
                for (int i = 0; i < count; i++)
                {
                    emitted.Add(buffer[i]);
                }
            },
            enableRfcommWorkerThread: false);

        // Première trame avec cumul non nul : établit la référence sans sauter le curseur.
        injector.Apply(new RrrMouseState(0, 400, 300, 0, 0), smoothLargeMoves: true);
        Assert.Empty(emitted);
        Assert.Equal((0L, 0L), injector.PendingSmoothedMouseDelta);

        // Mouvement relatif normal (+20, -10).
        injector.Apply(new RrrMouseState(0, 420, 290, 0, 0), smoothLargeMoves: true);
        Assert.Equal((20L, -10L), injector.PendingSmoothedMouseDelta);
        injector.ReleaseAll();
        Assert.Single(emitted);
        Assert.Equal(20, emitted[0].Data.Mouse.X);
        Assert.Equal(-10, emitted[0].Data.Mouse.Y);
        emitted.Clear();

        // §10.3 : la resynchronisation passe désormais par ResetMouseReference (et non par
        // une détection heuristique de retour à (0, 0) qui pourrait avaler un vrai mouvement).
        injector.ResetMouseReference();
        injector.Apply(new RrrMouseState(0, 0, 0, 0, 0), smoothLargeMoves: true);
        Assert.Empty(emitted);
        Assert.Equal((0L, 0L), injector.PendingSmoothedMouseDelta);

        // Mouvement suivant à partir de 0 : exact (+5, +7).
        injector.Apply(new RrrMouseState(0, 5, 7, 0, 0), smoothLargeMoves: false);
        Assert.Single(emitted);
        Assert.Equal(5, emitted[0].Data.Mouse.X);
        Assert.Equal(7, emitted[0].Data.Mouse.Y);
    }

    [Fact]
    public void UdpCumulativeMouseStatesInjectExactSuccessiveDeltasOnceWithoutJump()
    {
        List<WindowsInputInjector.INPUT> emitted = [];
        using WindowsInputInjector injector = new(
            (buffer, count) =>
            {
                for (int i = 0; i < count; i++)
                {
                    emitted.Add(buffer[i]);
                }
            },
            enableRfcommWorkerThread: false);

        // Première trame : simple référence de cumul, aucun saut de curseur.
        injector.Apply(new RrrMouseState(0, 100, 50, 0, 0), smoothLargeMoves: false);
        Assert.Empty(emitted);

        // Delta exact = nouveau cumul - ancien cumul, injecté une seule fois.
        injector.Apply(new RrrMouseState(0, 112, 47, 0, 0), smoothLargeMoves: false);
        Assert.Single(emitted);
        Assert.Equal(12, emitted[0].Data.Mouse.X);
        Assert.Equal(-3, emitted[0].Data.Mouse.Y);
        Assert.Equal(0x0001u, emitted[0].Data.Mouse.Flags); // MOUSEEVENTF_MOVE
        emitted.Clear();

        injector.Apply(new RrrMouseState(0, 130, 40, 0, 0), smoothLargeMoves: false);
        Assert.Single(emitted);
        Assert.Equal(18, emitted[0].Data.Mouse.X);
        Assert.Equal(-7, emitted[0].Data.Mouse.Y);
        emitted.Clear();

        // Trame de keepalive (même cumul renvoyé toutes les 50 ms) : aucun mouvement rejoué.
        injector.Apply(new RrrMouseState(0, 130, 40, 0, 0), smoothLargeMoves: false);
        Assert.Empty(emitted);

        // §10.3 : un vrai mouvement vers (0, 0) n'est pas avalé ; seule une réinitialisation
        // explicite de référence (veilleur / nouvelle session) resynchronise sans saut.
        injector.ResetMouseReference();
        injector.Apply(new RrrMouseState(0, 0, 0, 0, 0), smoothLargeMoves: false);
        Assert.Empty(emitted);
        injector.Apply(new RrrMouseState(0, -4, 6, 0, 0), smoothLargeMoves: false);
        Assert.Single(emitted);
        Assert.Equal(-4, emitted[0].Data.Mouse.X);
        Assert.Equal(6, emitted[0].Data.Mouse.Y);
    }

    [Fact]
    public void RfcommClickFlushesPendingSmoothedMoveBeforeButtonEvent()
    {
        List<WindowsInputInjector.INPUT> emitted = [];
        using WindowsInputInjector injector = new(
            (buffer, count) =>
            {
                for (int i = 0; i < count; i++)
                {
                    emitted.Add(buffer[i]);
                }
            },
            enableRfcommWorkerThread: false);

        injector.Apply(new RrrMouseState(0, 0, 0, 0, 0), smoothLargeMoves: true);
        injector.Apply(new RrrMouseState(0, 30, 15, 0, 0), smoothLargeMoves: true);

        // Un pas partiel de 1 ms (plafonné à 7 px/ms).
        Assert.True(injector.DrainSmoothedMouseStep(elapsedMs: 1));
        Assert.Single(emitted);
        int firstX = emitted[0].Data.Mouse.X;
        int firstY = emitted[0].Data.Mouse.Y;
        Assert.InRange(Math.Abs(firstX) + Math.Abs(firstY), 1, 7);

        // Clic gauche avant la fin du lissage : vidage immédiat du reste AVANT LeftDown.
        injector.Apply(new RrrMouseState(0x01, 30, 15, 0, 0), smoothLargeMoves: true);
        Assert.Equal(3, emitted.Count);
        Assert.Equal(30, emitted[0].Data.Mouse.X + emitted[1].Data.Mouse.X);
        Assert.Equal(15, emitted[0].Data.Mouse.Y + emitted[1].Data.Mouse.Y);
        Assert.Equal(0x0002u, emitted[2].Data.Mouse.Flags); // MOUSEEVENTF_LEFTDOWN
        Assert.Equal((0L, 0L), injector.PendingSmoothedMouseDelta);
    }
}
