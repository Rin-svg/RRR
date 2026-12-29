using Rrr.Companion.Protocol;

namespace Rrr.Companion.Input;

/// <summary>
/// Filtre de durée minimale d'appui côté Windows (§3.4) — pur et testable à horloge injectée.
///
/// - Retient chaque relâchement jusqu'à <see cref="MinPressDurationMs"/> ms après l'appui.
/// - Les appuis et mouvements continus (sticks, gâchettes, souris x/y/molette) passent aussitôt.
/// - D-pad : seul le retour au neutre (0) est retardé ; un changement de direction est immédiat.
/// - Clavier : un modificateur en attente est relâché avant la touche suivante.
/// - Deux appuis rapides sur le même bouton restent distincts (relâchement émis avant ré-appui).
/// - <see cref="ClearAll"/> (appelé par ReleaseAll) annule immédiatement toute attente.
/// </summary>
internal sealed class MinPressDurationFilter
{
    public const int MinPressDurationMs = 34;

    private readonly int _minPressDurationMs;
    private readonly Func<long> _clockMs;

    private readonly long[] _gamepadButtonPressedAt = new long[16];
    private ushort _gamepadHeldButtons;
    private ushort _gamepadPendingReleaseMask;
    private byte _gamepadDpad;
    private long _gamepadDpadPressedAt;
    private bool _gamepadDpadPendingNeutral;
    private RrrGamepadState? _lastGamepad;

    private readonly long[] _mouseButtonPressedAt = new long[8];
    private byte _mouseHeldButtons;
    private byte _mousePendingReleaseMask;
    private RrrMouseState? _lastMouse;

    private readonly long[] _modifierPressedAt = new long[8];
    private byte _heldModifiers;
    private byte _pendingModifierReleaseMask;
    private readonly Dictionary<byte, long> _usagePressedAt = [];
    private readonly HashSet<byte> _heldUsages = [];
    private readonly HashSet<byte> _pendingUsageReleases = [];

    public MinPressDurationFilter(
        int minPressDurationMs = MinPressDurationMs,
        Func<long>? clockMs = null)
    {
        _minPressDurationMs = minPressDurationMs;
        _clockMs = clockMs ?? (() => Environment.TickCount64);
    }

    public List<RrrGamepadState> FilterGamepad(RrrGamepadState incoming)
    {
        long now = _clockMs();
        List<RrrGamepadState> output = new(2);

        // Si un bouton déjà en attente de relâchement est ré-appuyé, OU si un autre bouton
        // est appuyé pendant un relâchement en attente (combo rapide Carré → Croix), on
        // relâche d'abord le bouton en attente pour éviter tout appui simultané fantôme.
        bool hasNewPress = (incoming.Buttons & ~_gamepadHeldButtons) != 0;
        ushort rePressed = (ushort)(incoming.Buttons & _gamepadPendingReleaseMask);
        ushort flushMask = hasNewPress ? _gamepadPendingReleaseMask : rePressed;
        if (flushMask != 0)
        {
            ushort releasedButtons = (ushort)(_gamepadHeldButtons & ~flushMask);
            output.Add(incoming with { Buttons = releasedButtons, Dpad = _gamepadDpad });
            _gamepadHeldButtons = releasedButtons;
            _gamepadPendingReleaseMask = (ushort)(_gamepadPendingReleaseMask & ~flushMask);
        }

        ushort nextButtons = incoming.Buttons;
        ushort nextPending = _gamepadPendingReleaseMask;
        for (int bit = 0; bit < 16; bit++)
        {
            ushort flag = (ushort)(1 << bit);
            bool wasHeld = (_gamepadHeldButtons & flag) != 0;
            bool wantHeld = (incoming.Buttons & flag) != 0;
            if (wantHeld && !wasHeld)
            {
                _gamepadButtonPressedAt[bit] = now;
                nextPending = (ushort)(nextPending & ~flag);
            }
            else if (!wantHeld && wasHeld)
            {
                if (now - _gamepadButtonPressedAt[bit] < _minPressDurationMs)
                {
                    nextButtons = (ushort)(nextButtons | flag);
                    nextPending = (ushort)(nextPending | flag);
                }
                else
                {
                    nextPending = (ushort)(nextPending & ~flag);
                }
            }
            else if (wantHeld && wasHeld)
            {
                nextPending = (ushort)(nextPending & ~flag);
            }
        }

        _gamepadHeldButtons = nextButtons;
        _gamepadPendingReleaseMask = nextPending;

        byte nextDpad;
        if (incoming.Dpad != 0)
        {
            if (incoming.Dpad != _gamepadDpad)
            {
                _gamepadDpadPressedAt = now;
            }

            _gamepadDpadPendingNeutral = false;
            nextDpad = incoming.Dpad;
        }
        else if (_gamepadDpad != 0)
        {
            if (now - _gamepadDpadPressedAt < _minPressDurationMs)
            {
                _gamepadDpadPendingNeutral = true;
                nextDpad = _gamepadDpad;
            }
            else
            {
                _gamepadDpadPendingNeutral = false;
                nextDpad = 0;
            }
        }
        else
        {
            _gamepadDpadPendingNeutral = false;
            nextDpad = 0;
        }

        _gamepadDpad = nextDpad;
        RrrGamepadState filtered = incoming with { Buttons = nextButtons, Dpad = nextDpad };
        _lastGamepad = filtered;
        output.Add(filtered);
        return output;
    }

    public RrrGamepadState? FlushGamepadDue()
    {
        if (_lastGamepad is null || (_gamepadPendingReleaseMask == 0 && !_gamepadDpadPendingNeutral))
        {
            return null;
        }

        long now = _clockMs();
        ushort nextButtons = _lastGamepad.Buttons;
        ushort nextPending = _gamepadPendingReleaseMask;
        bool changed = false;

        for (int bit = 0; bit < 16; bit++)
        {
            ushort flag = (ushort)(1 << bit);
            if ((nextPending & flag) != 0 && now - _gamepadButtonPressedAt[bit] >= _minPressDurationMs)
            {
                nextButtons = (ushort)(nextButtons & ~flag);
                nextPending = (ushort)(nextPending & ~flag);
                changed = true;
            }
        }

        byte nextDpad = _lastGamepad.Dpad;
        if (_gamepadDpadPendingNeutral && now - _gamepadDpadPressedAt >= _minPressDurationMs)
        {
            nextDpad = 0;
            _gamepadDpadPendingNeutral = false;
            changed = true;
        }

        if (!changed)
        {
            return null;
        }

        _gamepadHeldButtons = nextButtons;
        _gamepadPendingReleaseMask = nextPending;
        _gamepadDpad = nextDpad;
        _lastGamepad = _lastGamepad with { Buttons = nextButtons, Dpad = nextDpad };
        return _lastGamepad;
    }

    public RrrMouseState FilterMouse(RrrMouseState incoming)
    {
        long now = _clockMs();
        byte nextButtons = incoming.Buttons;
        byte nextPending = _mousePendingReleaseMask;

        for (int bit = 0; bit < 8; bit++)
        {
            byte flag = (byte)(1 << bit);
            bool wasHeld = (_mouseHeldButtons & flag) != 0;
            bool wantHeld = (incoming.Buttons & flag) != 0;
            if (wantHeld && !wasHeld)
            {
                _mouseButtonPressedAt[bit] = now;
                nextPending = (byte)(nextPending & ~flag);
            }
            else if (!wantHeld && wasHeld)
            {
                if (now - _mouseButtonPressedAt[bit] < _minPressDurationMs)
                {
                    nextButtons = (byte)(nextButtons | flag);
                    nextPending = (byte)(nextPending | flag);
                }
                else
                {
                    nextPending = (byte)(nextPending & ~flag);
                }
            }
            else if (wantHeld && wasHeld)
            {
                nextPending = (byte)(nextPending & ~flag);
            }
        }

        _mouseHeldButtons = nextButtons;
        _mousePendingReleaseMask = nextPending;
        RrrMouseState filtered = incoming with { Buttons = nextButtons };
        _lastMouse = filtered;
        return filtered;
    }

    public RrrMouseState? FlushMouseDue()
    {
        if (_lastMouse is null || _mousePendingReleaseMask == 0)
        {
            return null;
        }

        long now = _clockMs();
        byte nextButtons = _lastMouse.Buttons;
        byte nextPending = _mousePendingReleaseMask;
        bool changed = false;

        for (int bit = 0; bit < 8; bit++)
        {
            byte flag = (byte)(1 << bit);
            if ((nextPending & flag) != 0 && now - _mouseButtonPressedAt[bit] >= _minPressDurationMs)
            {
                nextButtons = (byte)(nextButtons & ~flag);
                nextPending = (byte)(nextPending & ~flag);
                changed = true;
            }
        }

        if (!changed)
        {
            return null;
        }

        _mouseHeldButtons = nextButtons;
        _mousePendingReleaseMask = nextPending;
        _lastMouse = _lastMouse with { Buttons = nextButtons };
        return _lastMouse;
    }

    public List<RrrKeyboardState> FilterKeyboard(RrrKeyboardState incoming)
    {
        long now = _clockMs();
        List<RrrKeyboardState> output = new(2);
        HashSet<byte> wantUsages = [.. incoming.Usages];
        bool hasNewKeyPress = wantUsages.Any(u => !_heldUsages.Contains(u));

        // §3.4 : au clavier, un modificateur en attente est relâché avant la touche suivante.
        if (hasNewKeyPress && _pendingModifierReleaseMask != 0)
        {
            byte flushedMods = (byte)(_heldModifiers & ~_pendingModifierReleaseMask);
            byte[] sortedHeld = [.. _heldUsages.OrderBy(u => u)];
            output.Add(new RrrKeyboardState(flushedMods, sortedHeld));
            _heldModifiers = flushedMods;
            _pendingModifierReleaseMask = 0;
        }

        byte nextMods = incoming.Modifiers;
        byte nextPendingMods = _pendingModifierReleaseMask;
        for (int bit = 0; bit < 8; bit++)
        {
            byte flag = (byte)(1 << bit);
            bool wasHeld = (_heldModifiers & flag) != 0;
            bool wantHeld = (incoming.Modifiers & flag) != 0;
            if (wantHeld && !wasHeld)
            {
                _modifierPressedAt[bit] = now;
                nextPendingMods = (byte)(nextPendingMods & ~flag);
            }
            else if (!wantHeld && wasHeld)
            {
                if (now - _modifierPressedAt[bit] < _minPressDurationMs)
                {
                    nextMods = (byte)(nextMods | flag);
                    nextPendingMods = (byte)(nextPendingMods | flag);
                }
                else
                {
                    nextPendingMods = (byte)(nextPendingMods & ~flag);
                }
            }
            else if (wantHeld && wasHeld)
            {
                nextPendingMods = (byte)(nextPendingMods & ~flag);
            }
        }

        _heldModifiers = nextMods;
        _pendingModifierReleaseMask = nextPendingMods;

        HashSet<byte> nextUsages = [];
        foreach (byte usage in wantUsages)
        {
            if (!_heldUsages.Contains(usage))
            {
                _usagePressedAt[usage] = now;
            }

            _pendingUsageReleases.Remove(usage);
            nextUsages.Add(usage);
        }

        foreach (byte usage in _heldUsages)
        {
            if (!wantUsages.Contains(usage))
            {
                long pressedAt = _usagePressedAt.GetValueOrDefault(usage, 0);
                if (now - pressedAt < _minPressDurationMs)
                {
                    nextUsages.Add(usage);
                    _pendingUsageReleases.Add(usage);
                }
                else
                {
                    _pendingUsageReleases.Remove(usage);
                    _usagePressedAt.Remove(usage);
                }
            }
        }

        _heldUsages.Clear();
        _heldUsages.UnionWith(nextUsages);
        output.Add(new RrrKeyboardState(nextMods, [.. nextUsages.OrderBy(u => u)]));
        return output;
    }

    public RrrKeyboardState? FlushKeyboardDue()
    {
        if (_pendingModifierReleaseMask == 0 && _pendingUsageReleases.Count == 0)
        {
            return null;
        }

        long now = _clockMs();
        byte nextMods = _heldModifiers;
        byte nextPendingMods = _pendingModifierReleaseMask;
        bool changed = false;

        for (int bit = 0; bit < 8; bit++)
        {
            byte flag = (byte)(1 << bit);
            if ((nextPendingMods & flag) != 0 && now - _modifierPressedAt[bit] >= _minPressDurationMs)
            {
                nextMods = (byte)(nextMods & ~flag);
                nextPendingMods = (byte)(nextPendingMods & ~flag);
                changed = true;
            }
        }

        foreach (byte usage in _pendingUsageReleases.ToArray())
        {
            long pressedAt = _usagePressedAt.GetValueOrDefault(usage, 0);
            if (now - pressedAt >= _minPressDurationMs)
            {
                _pendingUsageReleases.Remove(usage);
                _heldUsages.Remove(usage);
                _usagePressedAt.Remove(usage);
                changed = true;
            }
        }

        if (!changed)
        {
            return null;
        }

        _heldModifiers = nextMods;
        _pendingModifierReleaseMask = nextPendingMods;
        return new RrrKeyboardState(nextMods, [.. _heldUsages.OrderBy(u => u)]);
    }

    public int? NextDueDelayMs()
    {
        long now = _clockMs();
        long earliest = long.MaxValue;

        for (int bit = 0; bit < 16; bit++)
        {
            if ((_gamepadPendingReleaseMask & (1 << bit)) != 0)
            {
                earliest = Math.Min(earliest, _gamepadButtonPressedAt[bit] + _minPressDurationMs);
            }
        }

        if (_gamepadDpadPendingNeutral)
        {
            earliest = Math.Min(earliest, _gamepadDpadPressedAt + _minPressDurationMs);
        }

        for (int bit = 0; bit < 8; bit++)
        {
            if ((_mousePendingReleaseMask & (1 << bit)) != 0)
            {
                earliest = Math.Min(earliest, _mouseButtonPressedAt[bit] + _minPressDurationMs);
            }

            if ((_pendingModifierReleaseMask & (1 << bit)) != 0)
            {
                earliest = Math.Min(earliest, _modifierPressedAt[bit] + _minPressDurationMs);
            }
        }

        foreach (byte usage in _pendingUsageReleases)
        {
            if (_usagePressedAt.TryGetValue(usage, out long pressedAt))
            {
                earliest = Math.Min(earliest, pressedAt + _minPressDurationMs);
            }
        }

        if (earliest == long.MaxValue)
        {
            return null;
        }

        return (int)Math.Max(0, earliest - now);
    }

    public void ClearAll()
    {
        Array.Clear(_gamepadButtonPressedAt);
        _gamepadHeldButtons = 0;
        _gamepadPendingReleaseMask = 0;
        _gamepadDpad = 0;
        _gamepadDpadPressedAt = 0;
        _gamepadDpadPendingNeutral = false;
        _lastGamepad = null;

        Array.Clear(_mouseButtonPressedAt);
        _mouseHeldButtons = 0;
        _mousePendingReleaseMask = 0;
        _lastMouse = null;

        Array.Clear(_modifierPressedAt);
        _heldModifiers = 0;
        _pendingModifierReleaseMask = 0;
        _usagePressedAt.Clear();
        _heldUsages.Clear();
        _pendingUsageReleases.Clear();
    }
}
