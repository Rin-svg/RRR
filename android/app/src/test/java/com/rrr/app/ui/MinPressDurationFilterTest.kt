package com.rrr.app.ui

import com.rrr.app.connection.GamepadState
import com.rrr.app.connection.KeyboardState
import com.rrr.app.connection.MouseState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MinPressDurationFilterTest {
    private var now = 0L
    private val filter = MinPressDurationFilter(
        minPressDurationMs = MinPressDurationFilter.MIN_PRESS_DURATION_MS,
        nowMillis = { now },
    )

    private fun pad(buttons: Int = 0, dpad: Int = 0, leftX: Short = 0) =
        GamepadState(buttons = buttons, dpad = dpad, leftX = leftX, leftY = 0, rightX = 0, rightY = 0, leftTrigger = 0, rightTrigger = 0)

    @Test
    fun fiveMsTap_isHeldFor40Ms() {
        now = 100L
        val press = filter.filter(pad(buttons = 1)).toEmit.single() as GamepadState
        assertEquals(1, press.buttons)

        now = 105L
        val releaseEarly = filter.filter(pad(buttons = 0)).toEmit.single() as GamepadState
        assertEquals(1, releaseEarly.buttons)
        assertEquals(35L, filter.nextDueDelayMillis())

        now = 139L
        assertTrue(filter.flushDue().isEmpty())

        now = 140L
        val flushed = filter.flushDue().single() as GamepadState
        assertEquals(0, flushed.buttons)
        assertNull(filter.nextDueDelayMillis())
    }

    @Test
    fun analogMoves_areNeverDelayed() {
        now = 0L
        val move = filter.filter(pad(leftX = 12345)).toEmit.single() as GamepadState
        assertEquals(12345.toShort(), move.leftX)
        assertNull(filter.nextDueDelayMillis())
    }

    @Test
    fun twoRapidTaps_remainTwoDistinctTaps() {
        now = 0L
        val p1 = filter.filter(pad(buttons = 1)).toEmit.single() as GamepadState
        assertEquals(1, p1.buttons)

        now = 5L
        val r1 = filter.filter(pad(buttons = 0)).toEmit.single() as GamepadState
        assertEquals(1, r1.buttons)

        now = 10L
        val p2 = filter.filter(pad(buttons = 1)).toEmit
        assertEquals(2, p2.size)
        assertEquals(0, (p2[0] as GamepadState).buttons)
        assertEquals(1, (p2[1] as GamepadState).buttons)
    }

    @Test
    fun dpadDirectionChange_isImmediate_onlyReturnToNeutralIsDelayed() {
        now = 0L
        assertEquals(1, (filter.filter(pad(dpad = 1)).toEmit.single() as GamepadState).dpad)

        now = 5L
        // Haut -> Droite : immédiat !
        assertEquals(3, (filter.filter(pad(dpad = 3)).toEmit.single() as GamepadState).dpad)

        now = 10L
        // Droite -> Neutre : retenu jusqu'à 10 + 40 = 50 (changement à t=5)
        assertEquals(3, (filter.filter(pad(dpad = 0)).toEmit.single() as GamepadState).dpad)

        now = 45L
        assertEquals(0, (filter.flushDue().single() as GamepadState).dpad)
    }

    @Test
    fun keyboardModifierPendingRelease_isReleasedBeforeNextKey() {
        now = 0L
        filter.filter(KeyboardState(modifiers = 0x02, usages = emptyList())) // Left Shift down

        now = 5L
        val modUpEarly = filter.filter(KeyboardState(modifiers = 0x00, usages = emptyList())).toEmit.single() as KeyboardState
        assertEquals(0x02, modUpEarly.modifiers)

        now = 10L
        val nextKey = filter.filter(KeyboardState(modifiers = 0x00, usages = listOf(0x04))).toEmit
        assertEquals(2, nextKey.size)
        assertEquals(0x00, (nextKey[0] as KeyboardState).modifiers)
        assertTrue((nextKey[0] as KeyboardState).usages.isEmpty())
        assertEquals(listOf(0x04), (nextKey[1] as KeyboardState).usages)
    }

    @Test
    fun fastComboSquareToCross_flushesPendingReleaseBeforeNextButton() {
        val square = 0x0004
        val cross = 0x0001
        now = 0L
        assertEquals(square, (filter.filter(pad(buttons = square)).toEmit.single() as GamepadState).buttons)

        now = 5L
        // Relâchement anticipé de Carré : retenu si aucun autre bouton n'arrive.
        assertEquals(square, (filter.filter(pad(buttons = 0)).toEmit.single() as GamepadState).buttons)

        now = 15L
        // Croix appuyée : Carré est d'abord relâché avant l'appui de Croix (pas de Carré+Croix fantôme).
        val combo = filter.filter(pad(buttons = cross)).toEmit
        assertEquals(2, combo.size)
        assertEquals(0, (combo[0] as GamepadState).buttons)
        assertEquals(cross, (combo[1] as GamepadState).buttons)
    }

    @Test
    fun safetyRelease_bypassesFilterImmediately() {
        now = 0L
        filter.filter(pad(buttons = 1))
        filter.filter(MouseState(buttons = 1, x = 0, y = 0, wheelVertical = 0, wheelHorizontal = 0))
        now = 2L
        assertNotNull(filter.filter(pad(buttons = 0)))
        val safe = filter.forceSafetyRelease(pad(buttons = 0)) as GamepadState
        assertEquals(0, safe.buttons)
        assertNull(filter.nextDueDelayMillis())
    }
}
