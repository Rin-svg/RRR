using System.ComponentModel;
using System.Runtime.InteropServices;
using Rrr.Companion.Protocol;

namespace Rrr.Companion.Input;

internal interface IRrrInputInjector
{
    void Apply(RrrKeyboardState state);
    void Apply(RrrUnicodeState state);
    void Apply(RrrMouseState state);

    /// <summary>
    /// Application souris avec lissage optionnel des grands déplacements (rafales RFCOMM) :
    /// un bond accumulé est découpé en 2 à 4 sous-pas égaux (voir
    /// <see cref="RrrMouseSmoothing"/>) ; le chemin UDP (Wi-Fi/USB) passe par
    /// <see cref="Apply(RrrMouseState)"/> et reste strictement inchangé.
    /// </summary>
    void Apply(RrrMouseState state, bool smoothLargeMoves);

    /// <summary>
    /// §10.3 : oublie la référence de position cumulée souris après un relâchement du veilleur,
    /// pour que la première trame reçue à la reprise ne provoque aucun saut du curseur.
    /// </summary>
    void ResetMouseReference();

    void ReleaseAll();
}

internal interface IRrrGamepadInjector : IDisposable
{
    void Apply(RrrGamepadState state);
    void ReleaseAll();
}

/// <summary>
/// Code virtuel Windows de référence, code de scan PS/2 set 1 correspondant à la position
/// physique HID, et bit étendu (entrée pavé numérique, flèches, modificateurs droits).
/// Un scan à 0 signale une touche à injecter par VK (Pause : préfixe E1 non exprimable en scan).
/// </summary>
internal readonly record struct VirtualKey(ushort Code, ushort Scan, bool Extended);

internal sealed class WindowsInputInjector : IRrrInputInjector, IDisposable
{
    private const uint InputMouse = 0;
    private const uint InputKeyboard = 1;
    private const uint ExtendedKey = 0x0001;
    private const uint KeyUp = 0x0002;
    private const uint KeyUnicode = 0x0004;
    private const uint ScanCode = 0x0008;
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

    private const int WheelDelta = 120;
    private const int MaxBufferedInputs = 64;
    private static readonly int InputStructSize = Marshal.SizeOf<INPUT>();

    private static readonly ushort[] ModifierUsages = [0xe0, 0xe1, 0xe2, 0xe3, 0xe4, 0xe5, 0xe6, 0xe7];
    private readonly Action<INPUT[], int>? _customSender;
    private readonly object _mouseSync = new();
    private readonly RfcommMouseSmoother _rfcommSmoother = new(RrrMouseSmoothing.MaxPixelsPerMs);
    private readonly bool _enableRfcommWorkerThread;
    private readonly bool _enableMinPressFilter;
    private readonly MinPressDurationFilter _minPressFilter;
    private readonly System.Threading.Timer? _flushTimer;
    private Thread? _rfcommWorker;
    private bool _workerStop;
    private bool _disposed;

    private readonly HashSet<VirtualKey> _heldKeys = [];
    private readonly INPUT[] _inputBuffer = new INPUT[MaxBufferedInputs];
    private int _inputCount;
    private byte _mouseButtons;
    private bool _hasMouseReference;
    // Cumuls 32 bits signés : conservés en 64 bits pour calculer un delta exact
    // même au passage de Int32.MaxValue à Int32.MinValue.
    private long _mouseX;
    private long _mouseY;
    private long _wheelVertical;
    private long _wheelHorizontal;

    public WindowsInputInjector()
        : this(customSender: null, enableRfcommWorkerThread: true, enableMinPressFilter: true)
    {
    }

    internal WindowsInputInjector(
        Action<INPUT[], int>? customSender,
        bool enableRfcommWorkerThread = false,
        bool enableMinPressFilter = false,
        Func<long>? clockMs = null)
    {
        _customSender = customSender;
        _enableRfcommWorkerThread = enableRfcommWorkerThread;
        _enableMinPressFilter = enableMinPressFilter;
        _minPressFilter = new MinPressDurationFilter(MinPressDurationFilter.MinPressDurationMs, clockMs);
        if (enableMinPressFilter)
        {
            _flushTimer = new System.Threading.Timer(_ => FlushPendingDue(), null, Timeout.Infinite, Timeout.Infinite);
        }
    }

    public void Apply(RrrKeyboardState state)
    {
        lock (_mouseSync)
        {
            if (!_enableMinPressFilter)
            {
                ApplyKeyboardRaw(state);
                return;
            }

            foreach (RrrKeyboardState filtered in _minPressFilter.FilterKeyboard(state))
            {
                ApplyKeyboardRaw(filtered);
            }

            ScheduleFlushLocked();
        }
    }

    private void ApplyKeyboardRaw(RrrKeyboardState state)
    {
        HashSet<VirtualKey> desired = [];
        for (int bit = 0; bit < ModifierUsages.Length; bit++)
        {
            if ((state.Modifiers & (1 << bit)) != 0)
            {
                desired.Add(MapUsage(ModifierUsages[bit]));
            }
        }

        foreach (byte usage in state.Usages)
        {
            desired.Add(MapUsage(usage));
        }

        _inputCount = 0;
        foreach (VirtualKey key in _heldKeys)
        {
            if (!desired.Contains(key))
            {
                EnqueueInput(KeyboardInput(key, KeyUp));
            }
        }

        foreach (VirtualKey key in desired)
        {
            if (!_heldKeys.Contains(key))
            {
                EnqueueInput(KeyboardInput(key, 0));
            }
        }

        FlushInputs();
        _heldKeys.Clear();
        _heldKeys.UnionWith(desired);
    }

    public void Apply(RrrUnicodeState state)
    {
        if (string.IsNullOrEmpty(state.Text))
        {
            return;
        }

        _inputCount = 0;
        foreach (char codeUnit in state.Text)
        {
            EnqueueInput(UnicodeKeyboardInput(codeUnit, KeyUnicode));
            EnqueueInput(UnicodeKeyboardInput(codeUnit, KeyUnicode | KeyUp));
        }

        FlushInputs();
    }

    public void Apply(RrrMouseState state) => Apply(state, smoothLargeMoves: false);

    public void Apply(RrrMouseState state, bool smoothLargeMoves)
    {
        lock (_mouseSync)
        {
            if (_disposed)
            {
                return;
            }

            bool resync = RrrMouseSmoothing.ShouldResyncReference(
                _hasMouseReference,
                _mouseX,
                _mouseY,
                state.X,
                state.Y);

            int dx = resync ? 0 : UnwrapDelta(state.X - _mouseX);
            int dy = resync ? 0 : UnwrapDelta(state.Y - _mouseY);
            int wheelV = _hasMouseReference ? UnwrapDelta(state.WheelVertical - _wheelVertical) : 0;
            int wheelH = _hasMouseReference ? UnwrapDelta(state.WheelHorizontal - _wheelHorizontal) : 0;
            if (_enableMinPressFilter)
            {
                state = _minPressFilter.FilterMouse(state);
                ScheduleFlushLocked();
            }

            bool buttonsChanged = _mouseButtons != state.Buttons;
            bool wheelChanged = wheelV != 0 || wheelH != 0;

            // Toujours mettre à jour la référence (y compris sur keepalive / clic seul).
            byte previousButtons = _mouseButtons;
            _hasMouseReference = true;
            _mouseButtons = state.Buttons;
            _mouseX = state.X;
            _mouseY = state.Y;
            _wheelVertical = state.WheelVertical;
            _wheelHorizontal = state.WheelHorizontal;

            if (resync && !buttonsChanged && !wheelChanged)
            {
                _rfcommSmoother.Clear();
                return;
            }

            if (smoothLargeMoves && !buttonsChanged && !wheelChanged)
            {
                // Mouvement RFCOMM pur : lissé par le worker dédié à 7 px/ms avec reste entier exact.
                // §5.6 : en cas de demi-tour (signe opposé au reliquat), injecter le reliquat avant
                // d'accumuler le nouveau mouvement afin que l'aller et le retour restent visibles.
                if (dx != 0 || dy != 0)
                {
                    (int flushedX, int flushedY) = _rfcommSmoother.EnqueueWithReversalFlush(dx, dy);
                    if (flushedX != 0 || flushedY != 0)
                    {
                        _inputCount = 0;
                        EnqueueInput(MouseInput(flushedX, flushedY, 0, MouseMove));
                        FlushInputs();
                    }

                    EnsureRfcommWorkerLocked();
                    Monitor.Pulse(_mouseSync);
                }
                return;
            }

            // Chemin immédiat (Wi-Fi/USB inchangé, ou clic / molette / resync) :
            // vider immédiatement tout reste en attente avant chaque clic / événement discret.
            _inputCount = 0;
            while (_rfcommSmoother.HasPending)
            {
                (int pendingX, int pendingY) = _rfcommSmoother.FlushAll();
                if (pendingX != 0 || pendingY != 0)
                {
                    EnqueueInput(MouseInput(pendingX, pendingY, 0, MouseMove));
                }
            }

            if (dx != 0 || dy != 0)
            {
                EnqueueInput(MouseInput(dx, dy, 0, MouseMove));
            }

            AppendMouseButtonChanges(previousButtons, state.Buttons);
            AppendWheelDelta(wheelV, vertical: true);
            AppendWheelDelta(wheelH, vertical: false);
            FlushInputs();
        }
    }

    /// <summary>Vidage manuel déterministe d'un pas du worker RFCOMM (utilisé par le worker et les tests).</summary>
    internal bool DrainSmoothedMouseStep(int elapsedMs)
    {
        lock (_mouseSync)
        {
            if (!_rfcommSmoother.HasPending)
            {
                return false;
            }

            (int stepX, int stepY) = _rfcommSmoother.DrainStep(elapsedMs);
            if (stepX != 0 || stepY != 0)
            {
                _inputCount = 0;
                EnqueueInput(MouseInput(stepX, stepY, 0, MouseMove));
                FlushInputs();
            }

            return _rfcommSmoother.HasPending;
        }
    }

    internal (long PendingX, long PendingY) PendingSmoothedMouseDelta
    {
        get
        {
            lock (_mouseSync)
            {
                return (_rfcommSmoother.PendingX, _rfcommSmoother.PendingY);
            }
        }
    }

    public void ResetMouseReference()
    {
        lock (_mouseSync)
        {
            _hasMouseReference = false;
            _rfcommSmoother.Clear();
        }
    }

    private void FlushPendingDue()
    {
        lock (_mouseSync)
        {
            if (_disposed || !_enableMinPressFilter)
            {
                return;
            }

            RrrKeyboardState? kbDue = _minPressFilter.FlushKeyboardDue();
            if (kbDue is not null)
            {
                ApplyKeyboardRaw(kbDue);
            }

            RrrMouseState? mouseDue = _minPressFilter.FlushMouseDue();
            if (mouseDue is not null)
            {
                _inputCount = 0;
                AppendMouseButtonChanges(_mouseButtons, mouseDue.Buttons);
                _mouseButtons = mouseDue.Buttons;
                FlushInputs();
            }

            ScheduleFlushLocked();
        }
    }

    private void ScheduleFlushLocked()
    {
        if (_flushTimer is null)
        {
            return;
        }

        int? delayMs = _minPressFilter.NextDueDelayMs();
        _flushTimer.Change(delayMs ?? Timeout.Infinite, Timeout.Infinite);
    }

    public void ReleaseAll()
    {
        lock (_mouseSync)
        {
            _minPressFilter.ClearAll();
            _flushTimer?.Change(Timeout.Infinite, Timeout.Infinite);
            _inputCount = 0;
            // Vidage immédiat de tout reste souris avant relâchement des boutons.
            while (_rfcommSmoother.HasPending)
            {
                (int pendingX, int pendingY) = _rfcommSmoother.FlushAll();
                if (pendingX != 0 || pendingY != 0)
                {
                    EnqueueInput(MouseInput(pendingX, pendingY, 0, MouseMove));
                }
            }

            foreach (VirtualKey key in _heldKeys)
            {
                EnqueueInput(KeyboardInput(key, KeyUp));
            }

            AppendMouseButtonChanges(_mouseButtons, 0);
            FlushInputs();
            _heldKeys.Clear();
            _mouseButtons = 0;
            // Les cumuls de référence sont conservés pour ne pas rejouer d'anciens deltas.
        }
    }

    public void Dispose()
    {
        Thread? workerToJoin;
        System.Threading.Timer? timerToDispose;
        lock (_mouseSync)
        {
            if (_disposed)
            {
                return;
            }

            _disposed = true;
            _workerStop = true;
            _minPressFilter.ClearAll();
            _rfcommSmoother.Clear();
            workerToJoin = _rfcommWorker;
            _rfcommWorker = null;
            timerToDispose = _flushTimer;
            Monitor.PulseAll(_mouseSync);
        }

        timerToDispose?.Dispose();
        workerToJoin?.Join(millisecondsTimeout: 100);
    }

    private void EnsureRfcommWorkerLocked()
    {
        if (!_enableRfcommWorkerThread || _rfcommWorker is not null || _disposed)
        {
            return;
        }

        _workerStop = false;
        _rfcommWorker = new Thread(RfcommMouseWorkerLoop)
        {
            IsBackground = true,
            Name = "RrrRfcommMouseWorker",
            Priority = ThreadPriority.AboveNormal,
        };
        _rfcommWorker.Start();
    }

    private void RfcommMouseWorkerLoop()
    {
        long lastTick = System.Diagnostics.Stopwatch.GetTimestamp();
        while (true)
        {
            int stepX = 0;
            int stepY = 0;
            lock (_mouseSync)
            {
                while (!_workerStop && !_rfcommSmoother.HasPending)
                {
                    Monitor.Wait(_mouseSync);
                    lastTick = System.Diagnostics.Stopwatch.GetTimestamp();
                }

                if (_workerStop)
                {
                    return;
                }

                long now = System.Diagnostics.Stopwatch.GetTimestamp();
                int elapsedMs = (int)Math.Clamp(
                    System.Diagnostics.Stopwatch.GetElapsedTime(lastTick, now).TotalMilliseconds,
                    1,
                    16);
                lastTick = now;

                (stepX, stepY) = _rfcommSmoother.DrainStep(elapsedMs);
                if (stepX != 0 || stepY != 0)
                {
                    _inputCount = 0;
                    EnqueueInput(MouseInput(stepX, stepY, 0, MouseMove));
                    try
                    {
                        FlushInputs();
                    }
                    catch (Win32Exception)
                    {
                        _rfcommSmoother.Clear();
                    }
                }
            }

            // Cadence fine (~1 ms) tant que du reste entier est en file.
            Thread.Sleep(1);
        }
    }

    /// <summary>
    /// Construit les événements SendInput : relâchements d'abord, appuis ensuite.
    /// Relâcher avant d'appuyer évite les combinaisons parasites lors des changements
    /// rapides (par exemple relâcher Maj en même temps qu'appuyer une nouvelle lettre),
    /// et garantit que la touche CAPS_LOCK est bien vue en « down » puis en « up ».
    /// </summary>
    internal static List<INPUT> BuildKeyChanges(HashSet<VirtualKey> desired, HashSet<VirtualKey> held)
    {
        List<INPUT> events = [];
        foreach (VirtualKey key in held.Except(desired))
        {
            events.Add(KeyboardInput(key, KeyUp));
        }

        foreach (VirtualKey key in desired.Except(held))
        {
            events.Add(KeyboardInput(key, 0));
        }

        return events;
    }

    internal static List<INPUT> BuildUnicodeTextEvents(string text)
    {
        List<INPUT> events = new(text.Length * 2);
        foreach (char codeUnit in text)
        {
            events.Add(UnicodeKeyboardInput(codeUnit, KeyUnicode));
            events.Add(UnicodeKeyboardInput(codeUnit, KeyUnicode | KeyUp));
        }

        return events;
    }

    internal static int ScaleWheelDelta(int delta)
    {
        long scaled = (long)delta * WheelDelta;
        return (int)Math.Clamp(scaled, int.MinValue, int.MaxValue);
    }

    /// <summary>
    /// Envoie un raccourci Win + G ponctuel via SendInput pour ouvrir la Xbox Game Bar
    /// lorsque le bouton logo Xbox ou PS est pressé (front montant).
    /// </summary>
    internal static void SendXboxGameBarShortcut()
    {
        INPUT[] combo = BuildXboxGameBarShortcutEvents();
        SendInput((uint)combo.Length, combo, InputStructSize);
    }

    internal static INPUT[] BuildXboxGameBarShortcutEvents()
    {
        VirtualKey win = new(0x5b, 0x5b, true); // VK_LWIN
        VirtualKey g = new(0x47, 0x22, false);  // G (position physique)
        return
        [
            KeyboardInput(win, 0),
            KeyboardInput(g, 0),
            KeyboardInput(g, KeyUp),
            KeyboardInput(win, KeyUp),
        ];
    }

    private void EnqueueInput(in INPUT input)
    {
        if (_inputCount == _inputBuffer.Length)
        {
            FlushInputs();
        }

        _inputBuffer[_inputCount++] = input;
    }

    private void AppendMouseButtonChanges(byte previous, byte current)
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
                EnqueueInput(MouseInput(0, 0, data, isPressed ? down : up));
            }
        }
    }

    private void AppendWheelDelta(int delta, bool vertical)
    {
        if (delta == 0)
        {
            return;
        }

        int wheelUnits = ScaleWheelDelta(delta);
        EnqueueInput(MouseInput(0, 0, unchecked((uint)wheelUnits), vertical ? VerticalWheel : HorizontalWheel));
    }

    /// <summary>Réduit un écart de cumuls 32 bits à son delta signé le plus proche.</summary>
    private static int UnwrapDelta(long rawDelta) => unchecked((int)rawDelta);

    private void FlushInputs()
    {
        int count = _inputCount;
        if (count == 0)
        {
            return;
        }

        _inputCount = 0;
        if (_customSender is not null)
        {
            _customSender(_inputBuffer, count);
            return;
        }

        uint sent = SendInput((uint)count, _inputBuffer, InputStructSize);
        if (sent != count)
        {
            throw new Win32Exception(
                Marshal.GetLastWin32Error(),
                "Windows a rejeté l'injection d'une ou plusieurs entrées (SendInput)");
        }
    }

    internal static ushort ToVirtualKey(int usage) => MapUsage(usage).Code;

    // Codes de scan PS/2 set 1 des lettres A..Z (usages HID 0x04..0x1d).
    private static readonly ushort[] LetterScans =
    [
        0x1e, 0x30, 0x2e, 0x20, 0x12, 0x21, 0x22, 0x23, 0x17, 0x24, 0x25, 0x26, 0x32,
        0x31, 0x18, 0x19, 0x10, 0x13, 0x1f, 0x14, 0x16, 0x2f, 0x11, 0x2d, 0x15, 0x2c,
    ];

    // Codes de scan du pavé numérique 1..9 (usages HID 0x59..0x61).
    private static readonly ushort[] NumpadScans = [0x4f, 0x50, 0x51, 0x4b, 0x4c, 0x4d, 0x47, 0x48, 0x49];

    /// <summary>
    /// Correspondance HID (page 0x07) → code de scan PS/2 set 1 + indicateur étendu.
    /// L'injection par code de scan laisse Windows appliquer la disposition active du PC :
    /// les usages HID décrivent des positions physiques, pas des caractères logiques.
    /// Le code virtuel est conservé pour les références et les tests, ainsi que pour Pause.
    /// Les bits de modificateurs HID suivent l'ordre :
    /// 0 Ctrl G, 1 Maj G, 2 Alt G, 3 Win G, 4 Ctrl D, 5 Maj D, 6 AltGr, 7 Win D.
    /// </summary>
    internal static VirtualKey MapUsage(int usage)
    {
        if (usage is >= 0xe0 and <= 0xe7)
        {
            return usage switch
            {
                0xe0 => new VirtualKey(0xa2, 0x1d, false), // VK_LCONTROL
                0xe1 => new VirtualKey(0xa0, 0x2a, false), // VK_LSHIFT
                0xe2 => new VirtualKey(0xa4, 0x38, false), // VK_LMENU
                0xe3 => new VirtualKey(0x5b, 0x5b, true),  // VK_LWIN
                0xe4 => new VirtualKey(0xa3, 0x1d, true),  // VK_RCONTROL
                0xe5 => new VirtualKey(0xa1, 0x36, false), // VK_RSHIFT
                0xe6 => new VirtualKey(0xa5, 0x38, true),  // VK_RMENU (AltGr)
                0xe7 => new VirtualKey(0x5c, 0x5c, true),  // VK_RWIN
                _ => throw new RrrProtocolException("unsupported keyboard modifier"),
            };
        }

        if (usage is >= 0x04 and <= 0x1d)
        {
            int offset = usage - 0x04;
            return new VirtualKey((ushort)(0x41 + offset), LetterScans[offset], false);
        }

        if (usage is >= 0x1e and <= 0x26)
        {
            int offset = usage - 0x1e;
            return new VirtualKey((ushort)('1' + offset), (ushort)(0x02 + offset), false);
        }

        if (usage == 0x27)
        {
            return new VirtualKey((ushort)'0', 0x0b, false);
        }

        if (usage is >= 0x3a and <= 0x45)
        {
            int offset = usage - 0x3a;
            ushort scan = offset < 10 ? (ushort)(0x3b + offset) : (ushort)(0x57 + offset - 10);
            return new VirtualKey((ushort)(0x70 + offset), scan, false); // F1..F12
        }

        if (usage is >= 0x68 and <= 0x73)
        {
            int offset = usage - 0x68;
            ushort scan = offset == 11 ? (ushort)0x76 : (ushort)(0x64 + offset);
            return new VirtualKey((ushort)(0x7c + offset), scan, true); // F13..F24
        }

        if (usage is >= 0x59 and <= 0x61)
        {
            int offset = usage - 0x59;
            return new VirtualKey((ushort)(0x61 + offset), NumpadScans[offset], false); // Pavé 1..9
        }

        return usage switch
        {
            0x28 => new VirtualKey(0x0d, 0x1c, false),  // Entrée
            0x29 => new VirtualKey(0x1b, 0x01, false),  // Échap
            0x2a => new VirtualKey(0x08, 0x0e, false),  // Retour arrière
            0x2b => new VirtualKey(0x09, 0x0f, false),  // Tab
            0x2c => new VirtualKey(0x20, 0x39, false),  // Espace
            0x2d => new VirtualKey(0xbd, 0x0c, false),  // - _
            0x2e => new VirtualKey(0xbb, 0x0d, false),  // = +
            0x2f => new VirtualKey(0xdb, 0x1a, false),  // [ {
            0x30 => new VirtualKey(0xdd, 0x1b, false),  // ] }
            0x31 => new VirtualKey(0xdc, 0x2b, false),  // \ |
            0x32 => new VirtualKey(0xe2, 0x56, true),   // Non-US # ~ (VK_OEM_102)
            0x33 => new VirtualKey(0xba, 0x27, false),  // ; :
            0x34 => new VirtualKey(0xde, 0x28, false),  // ' "
            0x35 => new VirtualKey(0xc0, 0x29, false),  // ` ~
            0x36 => new VirtualKey(0xbc, 0x33, false),  // , <
            0x37 => new VirtualKey(0xbe, 0x34, false),  // . >
            0x38 => new VirtualKey(0xbf, 0x35, false),  // / ?
            0x39 => new VirtualKey(0x14, 0x3a, false),  // Verr. Maj (bascule réelle sur le PC)
            0x46 => new VirtualKey(0x2c, 0x37, true),   // Impr. écran
            0x47 => new VirtualKey(0x91, 0x46, false),  // Arrêt défilement
            0x48 => new VirtualKey(0x13, 0, false),     // Pause (préfixe E1 : injection par VK)
            0x49 => new VirtualKey(0x2d, 0x52, true),   // Insert
            0x4a => new VirtualKey(0x24, 0x47, true),   // Début
            0x4b => new VirtualKey(0x21, 0x49, true),   // Page précédente
            0x4c => new VirtualKey(0x2e, 0x53, true),   // Suppr
            0x4d => new VirtualKey(0x23, 0x4f, true),   // Fin
            0x4e => new VirtualKey(0x22, 0x51, true),   // Page suivante
            0x4f => new VirtualKey(0x27, 0x4d, true),   // Flèche droite
            0x50 => new VirtualKey(0x25, 0x4b, true),   // Flèche gauche
            0x51 => new VirtualKey(0x28, 0x50, true),   // Flèche bas
            0x52 => new VirtualKey(0x26, 0x48, true),   // Flèche haut
            0x53 => new VirtualKey(0x90, 0x45, false),  // Verr. num
            0x54 => new VirtualKey(0x6f, 0x35, true),   // Pavé /
            0x55 => new VirtualKey(0x6a, 0x37, false),  // Pavé *
            0x56 => new VirtualKey(0x6d, 0x4a, false),  // Pavé -
            0x57 => new VirtualKey(0x6b, 0x4e, false),  // Pavé +
            0x58 => new VirtualKey(0x0d, 0x1c, true),   // Entrée du pavé (bit étendu)
            0x62 => new VirtualKey(0x60, 0x52, false),  // Pavé 0
            0x63 => new VirtualKey(0x6e, 0x53, false),  // Pavé .
            0x64 => new VirtualKey(0xe2, 0x56, true),   // Non-US \ | (AZERTY < >)
            0x65 => new VirtualKey(0x5d, 0x5d, true),   // Menu contextuel
            0x67 => new VirtualKey(0xbb, 0x55, false),  // Pavé =
            _ => throw new RrrProtocolException("keyboard usage has no Windows key mapping"),
        };
    }

    private static INPUT UnicodeKeyboardInput(char utf16CodeUnit, uint flags) =>
        new()
        {
            Type = InputKeyboard,
            Data = new INPUTUNION
            {
                Keyboard = new KEYBDINPUT
                {
                    VirtualKey = 0,
                    ScanCode = utf16CodeUnit,
                    Flags = flags,
                },
            },
        };

    private static INPUT KeyboardInput(VirtualKey key, uint flags)
    {
        bool byScan = key.Scan != 0;
        return new()
        {
            Type = InputKeyboard,
            Data = new INPUTUNION
            {
                Keyboard = new KEYBDINPUT
                {
                    VirtualKey = byScan ? (ushort)0 : key.Code,
                    ScanCode = key.Scan,
                    Flags = flags | (key.Extended ? ExtendedKey : 0) | (byScan ? ScanCode : 0),
                },
            },
        };
    }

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
    internal struct INPUT
    {
        public uint Type;
        public INPUTUNION Data;
    }

    [StructLayout(LayoutKind.Explicit)]
    internal struct INPUTUNION
    {
        [FieldOffset(0)]
        public MOUSEINPUT Mouse;

        [FieldOffset(0)]
        public KEYBDINPUT Keyboard;
    }

    [StructLayout(LayoutKind.Sequential)]
    internal struct MOUSEINPUT
    {
        public int X;
        public int Y;
        public uint MouseData;
        public uint Flags;
        public uint Time;
        public UIntPtr ExtraInfo;
    }

    [StructLayout(LayoutKind.Sequential)]
    internal struct KEYBDINPUT
    {
        public ushort VirtualKey;
        public ushort ScanCode;
        public uint Flags;
        public uint Time;
        public UIntPtr ExtraInfo;
    }
}
