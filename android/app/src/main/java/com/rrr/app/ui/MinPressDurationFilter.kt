package com.rrr.app.ui

import com.rrr.app.connection.GamepadState
import com.rrr.app.connection.InputState
import com.rrr.app.connection.KeyboardState
import com.rrr.app.connection.MouseState
import com.rrr.app.connection.UnicodeTextState

/**
 * Filtre de durée minimale d'appui (§3.4) — pur et testable à horloge injectée.
 *
 * - Les appuis et mouvements continus (sticks, gâchettes, souris x/y/molette) passent sans délai.
 * - Un relâchement survenant avant [minPressDurationMs] est retenu jusqu'à l'échéance.
 * - D-pad : seul le retour au neutre (0) est retardé ; un changement de direction est immédiat.
 * - Clavier : si un modificateur est en attente de relâchement et qu'une nouvelle touche est
 *   appuyée, le modificateur est relâché avant l'appui de la nouvelle touche (§3.4).
 * - Un relâchement de sécurité ([forceSafetyRelease]) contourne entièrement le filtre.
 */
class MinPressDurationFilter(
    private val minPressDurationMs: Long = MIN_PRESS_DURATION_MS,
    private val nowMillis: () -> Long,
) {
    /** Résultat d'un filtrage : liste ordonnée des états à émettre immédiatement. */
    data class FilterResult(
        val toEmit: List<InputState>,
    )

    private val gamepadButtonPressedAt = LongArray(16)
    private var gamepadHeldButtons = 0
    private var gamepadPendingReleaseMask = 0
    private var gamepadDpad = 0
    private var gamepadDpadPressedAt = 0L
    private var gamepadDpadPendingNeutral = false
    private var lastGamepad: GamepadState? = null

    private val mouseButtonPressedAt = LongArray(8)
    private var mouseHeldButtons = 0
    private var mousePendingReleaseMask = 0
    private var lastMouse: MouseState? = null

    private val modifierPressedAt = LongArray(8)
    private var heldModifiers = 0
    private var pendingModifierReleaseMask = 0
    private val usagePressedAt = HashMap<Int, Long>()
    private val heldUsages = LinkedHashSet<Int>()
    private val pendingUsageReleases = LinkedHashSet<Int>()

    /** Filtre un état entrant. Peut renvoyer 1 ou 2 états (ex. relâchement modificateur avant touche). */
    fun filter(incoming: InputState): FilterResult {
        val now = nowMillis()
        return when (incoming) {
            is GamepadState -> FilterResult(filterGamepad(incoming, now))
            is MouseState -> FilterResult(listOf(filterMouse(incoming, now)))
            is KeyboardState -> FilterResult(filterKeyboard(incoming, now))
            is UnicodeTextState -> FilterResult(listOf(incoming))
        }
    }

    /**
     * Vérifie les relâchements devenus échus à l'instant courant et renvoie l'état mis à jour
     * s'il y a au moins une libération arrivée à échéance.
     */
    fun flushDue(): List<InputState> {
        val now = nowMillis()
        val out = ArrayList<InputState>(2)

        flushGamepadDue(now)?.let(out::add)
        flushMouseDue(now)?.let(out::add)
        flushKeyboardDue(now)?.let(out::add)

        return out
    }

    /**
     * Délai (en ms) jusqu'au prochain relâchement retenu, ou `null` si rien n'est en attente.
     */
    fun nextDueDelayMillis(): Long? {
        val now = nowMillis()
        var earliest = Long.MAX_VALUE

        var mask = gamepadPendingReleaseMask
        for (bit in 0 until 16) {
            if ((mask and (1 shl bit)) != 0) {
                earliest = minOf(earliest, gamepadButtonPressedAt[bit] + minPressDurationMs)
            }
        }
        if (gamepadDpadPendingNeutral) {
            earliest = minOf(earliest, gamepadDpadPressedAt + minPressDurationMs)
        }

        mask = mousePendingReleaseMask
        for (bit in 0 until 8) {
            if ((mask and (1 shl bit)) != 0) {
                earliest = minOf(earliest, mouseButtonPressedAt[bit] + minPressDurationMs)
            }
        }

        mask = pendingModifierReleaseMask
        for (bit in 0 until 8) {
            if ((mask and (1 shl bit)) != 0) {
                earliest = minOf(earliest, modifierPressedAt[bit] + minPressDurationMs)
            }
        }
        for (usage in pendingUsageReleases) {
            val pressedAt = usagePressedAt[usage] ?: continue
            earliest = minOf(earliest, pressedAt + minPressDurationMs)
        }

        return if (earliest == Long.MAX_VALUE) null else (earliest - now).coerceAtLeast(0L)
    }

    /**
     * Relâchement de sécurité (arrière-plan, perte de focus, fermeture d'écran, UI figée) :
     * annule immédiatement toute attente et laisse passer l'état tel quel.
     */
    fun forceSafetyRelease(state: InputState): InputState {
        clearAll()
        return state
    }

    fun clearAll() {
        gamepadButtonPressedAt.fill(0L)
        gamepadHeldButtons = 0
        gamepadPendingReleaseMask = 0
        gamepadDpad = 0
        gamepadDpadPressedAt = 0L
        gamepadDpadPendingNeutral = false
        lastGamepad = null

        mouseButtonPressedAt.fill(0L)
        mouseHeldButtons = 0
        mousePendingReleaseMask = 0
        lastMouse = null

        modifierPressedAt.fill(0L)
        heldModifiers = 0
        pendingModifierReleaseMask = 0
        usagePressedAt.clear()
        heldUsages.clear()
        pendingUsageReleases.clear()
    }

    private fun filterGamepad(incoming: GamepadState, now: Long): List<InputState> {
        val out = ArrayList<InputState>(2)
        // Si un bouton déjà en attente de relâchement est ré-appuyé, OU si un autre bouton
        // est appuyé pendant un relâchement en attente (combo rapide Carré → Croix), on
        // relâche d'abord le bouton en attente pour éviter tout appui simultané fantôme.
        val hasNewPress = (incoming.buttons and gamepadHeldButtons.inv()) != 0
        val rePressedMask = incoming.buttons and gamepadPendingReleaseMask
        val flushMask = if (hasNewPress) gamepadPendingReleaseMask else rePressedMask
        if (flushMask != 0) {
            val releasedButtons = gamepadHeldButtons and flushMask.inv()
            val releaseState = incoming.copy(
                buttons = releasedButtons,
                dpad = gamepadDpad,
            )
            out.add(releaseState)
            gamepadHeldButtons = releasedButtons
            gamepadPendingReleaseMask = gamepadPendingReleaseMask and flushMask.inv()
        }

        var nextButtons = incoming.buttons
        var newPending = gamepadPendingReleaseMask
        for (bit in 0 until 16) {
            val flag = 1 shl bit
            val wasHeld = (gamepadHeldButtons and flag) != 0
            val wantHeld = (incoming.buttons and flag) != 0
            when {
                wantHeld && !wasHeld -> {
                    gamepadButtonPressedAt[bit] = now
                    newPending = newPending and flag.inv()
                }
                !wantHeld && wasHeld -> {
                    val elapsed = now - gamepadButtonPressedAt[bit]
                    if (elapsed < minPressDurationMs) {
                        nextButtons = nextButtons or flag
                        newPending = newPending or flag
                    } else {
                        newPending = newPending and flag.inv()
                    }
                }
                wantHeld && wasHeld -> {
                    newPending = newPending and flag.inv()
                }
            }
        }
        gamepadHeldButtons = nextButtons
        gamepadPendingReleaseMask = newPending

        val nextDpad = when {
            // Changement de direction (ou nouvel appui) : immédiat.
            incoming.dpad != 0 -> {
                if (incoming.dpad != gamepadDpad) {
                    gamepadDpadPressedAt = now
                }
                gamepadDpadPendingNeutral = false
                incoming.dpad
            }
            // Retour au neutre : retardé uniquement si la durée minimale n'est pas atteinte.
            gamepadDpad != 0 -> {
                val elapsed = now - gamepadDpadPressedAt
                if (elapsed < minPressDurationMs) {
                    gamepadDpadPendingNeutral = true
                    gamepadDpad
                } else {
                    gamepadDpadPendingNeutral = false
                    0
                }
            }
            else -> {
                gamepadDpadPendingNeutral = false
                0
            }
        }
        gamepadDpad = nextDpad

        val filtered = incoming.copy(buttons = nextButtons, dpad = nextDpad)
        lastGamepad = filtered
        out.add(filtered)
        return out
    }

    private fun flushGamepadDue(now: Long): GamepadState? {
        val current = lastGamepad ?: return null
        if (gamepadPendingReleaseMask == 0 && !gamepadDpadPendingNeutral) return null

        var nextButtons = current.buttons
        var nextPending = gamepadPendingReleaseMask
        var changed = false
        for (bit in 0 until 16) {
            val flag = 1 shl bit
            if ((nextPending and flag) != 0 && now - gamepadButtonPressedAt[bit] >= minPressDurationMs) {
                nextButtons = nextButtons and flag.inv()
                nextPending = nextPending and flag.inv()
                changed = true
            }
        }
        var nextDpad = current.dpad
        if (gamepadDpadPendingNeutral && now - gamepadDpadPressedAt >= minPressDurationMs) {
            nextDpad = 0
            gamepadDpadPendingNeutral = false
            changed = true
        }
        if (!changed) return null

        gamepadHeldButtons = nextButtons
        gamepadPendingReleaseMask = nextPending
        gamepadDpad = nextDpad
        return current.copy(buttons = nextButtons, dpad = nextDpad).also { lastGamepad = it }
    }

    private fun filterMouse(incoming: MouseState, now: Long): MouseState {
        var nextButtons = incoming.buttons
        var newPending = mousePendingReleaseMask
        for (bit in 0 until 8) {
            val flag = 1 shl bit
            val wasHeld = (mouseHeldButtons and flag) != 0
            val wantHeld = (incoming.buttons and flag) != 0
            when {
                wantHeld && !wasHeld -> {
                    mouseButtonPressedAt[bit] = now
                    newPending = newPending and flag.inv()
                }
                !wantHeld && wasHeld -> {
                    if (now - mouseButtonPressedAt[bit] < minPressDurationMs) {
                        nextButtons = nextButtons or flag
                        newPending = newPending or flag
                    } else {
                        newPending = newPending and flag.inv()
                    }
                }
                wantHeld && wasHeld -> {
                    newPending = newPending and flag.inv()
                }
            }
        }
        mouseHeldButtons = nextButtons
        mousePendingReleaseMask = newPending
        return incoming.copy(buttons = nextButtons).also { lastMouse = it }
    }

    private fun flushMouseDue(now: Long): MouseState? {
        val current = lastMouse ?: return null
        if (mousePendingReleaseMask == 0) return null

        var nextButtons = current.buttons
        var nextPending = mousePendingReleaseMask
        var changed = false
        for (bit in 0 until 8) {
            val flag = 1 shl bit
            if ((nextPending and flag) != 0 && now - mouseButtonPressedAt[bit] >= minPressDurationMs) {
                nextButtons = nextButtons and flag.inv()
                nextPending = nextPending and flag.inv()
                changed = true
            }
        }
        if (!changed) return null

        mouseHeldButtons = nextButtons
        mousePendingReleaseMask = nextPending
        return current.copy(buttons = nextButtons).also { lastMouse = it }
    }

    private fun filterKeyboard(incoming: KeyboardState, now: Long): List<InputState> {
        val out = ArrayList<InputState>(2)
        val wantUsages = incoming.usages.toSet()
        val hasNewKeyPress = wantUsages.any { it !in heldUsages }

        // §3.4 : au clavier, un modificateur en attente est relâché avant la touche suivante.
        if (hasNewKeyPress && pendingModifierReleaseMask != 0) {
            val flushedMods = heldModifiers and pendingModifierReleaseMask.inv()
            out.add(
                KeyboardState(
                    modifiers = flushedMods,
                    usages = heldUsages.toList().sorted(),
                ),
            )
            heldModifiers = flushedMods
            pendingModifierReleaseMask = 0
        }

        var nextMods = incoming.modifiers
        var nextPendingMods = pendingModifierReleaseMask
        for (bit in 0 until 8) {
            val flag = 1 shl bit
            val wasHeld = (heldModifiers and flag) != 0
            val wantHeld = (incoming.modifiers and flag) != 0
            when {
                wantHeld && !wasHeld -> {
                    modifierPressedAt[bit] = now
                    nextPendingMods = nextPendingMods and flag.inv()
                }
                !wantHeld && wasHeld -> {
                    if (now - modifierPressedAt[bit] < minPressDurationMs) {
                        nextMods = nextMods or flag
                        nextPendingMods = nextPendingMods or flag
                    } else {
                        nextPendingMods = nextPendingMods and flag.inv()
                    }
                }
                wantHeld && wasHeld -> {
                    nextPendingMods = nextPendingMods and flag.inv()
                }
            }
        }
        heldModifiers = nextMods
        pendingModifierReleaseMask = nextPendingMods

        val nextUsages = LinkedHashSet<Int>()
        for (usage in wantUsages) {
            if (usage !in heldUsages) {
                usagePressedAt[usage] = now
            }
            pendingUsageReleases.remove(usage)
            nextUsages.add(usage)
        }
        for (usage in heldUsages) {
            if (usage !in wantUsages) {
                val pressedAt = usagePressedAt[usage] ?: 0L
                if (now - pressedAt < minPressDurationMs) {
                    nextUsages.add(usage)
                    pendingUsageReleases.add(usage)
                } else {
                    pendingUsageReleases.remove(usage)
                    usagePressedAt.remove(usage)
                }
            }
        }
        heldUsages.clear()
        heldUsages.addAll(nextUsages)

        out.add(KeyboardState(modifiers = nextMods, usages = nextUsages.sorted()))
        return out
    }

    private fun flushKeyboardDue(now: Long): KeyboardState? {
        if (pendingModifierReleaseMask == 0 && pendingUsageReleases.isEmpty()) return null

        var nextMods = heldModifiers
        var nextPendingMods = pendingModifierReleaseMask
        var changed = false
        for (bit in 0 until 8) {
            val flag = 1 shl bit
            if ((nextPendingMods and flag) != 0 && now - modifierPressedAt[bit] >= minPressDurationMs) {
                nextMods = nextMods and flag.inv()
                nextPendingMods = nextPendingMods and flag.inv()
                changed = true
            }
        }
        val iterator = pendingUsageReleases.iterator()
        while (iterator.hasNext()) {
            val usage = iterator.next()
            val pressedAt = usagePressedAt[usage] ?: 0L
            if (now - pressedAt >= minPressDurationMs) {
                iterator.remove()
                heldUsages.remove(usage)
                usagePressedAt.remove(usage)
                changed = true
            }
        }
        if (!changed) return null

        heldModifiers = nextMods
        pendingModifierReleaseMask = nextPendingMods
        return KeyboardState(modifiers = nextMods, usages = heldUsages.sorted())
    }

    companion object {
        const val MIN_PRESS_DURATION_MS = 40L
    }
}
