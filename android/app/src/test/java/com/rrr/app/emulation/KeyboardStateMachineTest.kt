package com.rrr.app.emulation

import com.rrr.app.ui.ControlSender
import com.rrr.app.connection.KeyboardState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardStateMachineTest {

    private class Clock(var time: Long = 1_000L) {
        fun now(): Long = time
        fun advance(ms: Long) {
            time += ms
        }
    }

    @Test
    fun caps_lock_toggle_sends_real_caps_lock_usage_to_pc() {
        val machine = KeyboardStateMachine()
        val toggled = machine.press(KeyboardKey.CAPS_LOCK)

        assertTrue(toggled.emitCapsLockTap)
        assertTrue(toggled.capsLocked)
        assertTrue(KeyboardKey.CAPS_LOCK in toggled.state.pressedKeys)
        val connection = ControlSender.toConnection(toggled.state) as KeyboardState
        assertTrue(0x39 in connection.usages)

        val ended = machine.finishCapsLockTap()
        assertFalse(ended.emitCapsLockTap)
        assertFalse(KeyboardKey.CAPS_LOCK in ended.state.pressedKeys)
        assertTrue(ended.capsLocked)
    }

    @Test
    fun one_shot_shift_survives_release_of_first_of_several_held_keys() {
        val clock = Clock()
        val machine = KeyboardStateMachine { clock.now() }

        machine.press(KeyboardKey.LEFT_SHIFT)
        clock.advance(80)
        val shiftReleased = machine.release(KeyboardKey.LEFT_SHIFT)
        assertTrue(shiftReleased.oneShotShift)
        assertFalse(KeyboardKey.LEFT_SHIFT in shiftReleased.state.pressedKeys)

        val aPressed = machine.press(KeyboardKey.A)
        assertEquals(0x02, (ControlSender.toConnection(aPressed.state) as KeyboardState).modifiers)
        assertTrue(KeyboardKey.A in aPressed.state.pressedKeys)

        val bPressed = machine.press(KeyboardKey.B)
        assertEquals(0x02, (ControlSender.toConnection(bPressed.state) as KeyboardState).modifiers)
        assertTrue(KeyboardKey.B in bPressed.state.pressedKeys)

        // Relâcher la première touche ne doit pas couper le Shift pour la suivante.
        val aReleased = machine.release(KeyboardKey.A)
        assertEquals(0x02, (ControlSender.toConnection(aReleased.state) as KeyboardState).modifiers)
        assertTrue(machine.isOneShotShift)

        val bReleased = machine.release(KeyboardKey.B)
        assertEquals(0, (ControlSender.toConnection(bReleased.state) as KeyboardState).modifiers)
        assertFalse(machine.isOneShotShift)
    }

    @Test
    fun double_tap_shift_toggles_caps_lock() {
        val clock = Clock()
        val machine = KeyboardStateMachine { clock.now() }

        machine.press(KeyboardKey.LEFT_SHIFT)
        clock.advance(60)
        val firstTap = machine.release(KeyboardKey.LEFT_SHIFT)
        assertTrue(firstTap.oneShotShift)
        assertFalse(firstTap.emitCapsLockTap)

        clock.advance(120)
        machine.press(KeyboardKey.RIGHT_SHIFT)
        clock.advance(60)
        val secondTap = machine.release(KeyboardKey.RIGHT_SHIFT)

        assertTrue(secondTap.emitCapsLockTap)
        assertTrue(secondTap.capsLocked)
        assertFalse(secondTap.oneShotShift)
        assertTrue(KeyboardKey.CAPS_LOCK in secondTap.state.pressedKeys)
    }

    @Test
    fun held_shift_with_other_keys_does_not_turn_into_one_shot_or_caps() {
        val clock = Clock()
        val machine = KeyboardStateMachine { clock.now() }

        machine.press(KeyboardKey.RIGHT_SHIFT)
        clock.advance(40)
        machine.press(KeyboardKey.A)
        clock.advance(40)
        val aReleased = machine.release(KeyboardKey.A)
        assertTrue(machine.isShiftHeld)
        assertEquals(0x20, (ControlSender.toConnection(aReleased.state) as KeyboardState).modifiers)

        clock.advance(40)
        val shiftReleased = machine.release(KeyboardKey.RIGHT_SHIFT)
        assertFalse(shiftReleased.emitCapsLockTap)
        assertFalse(shiftReleased.capsLocked)
        assertFalse(machine.isOneShotShift)
        assertEquals(0, (ControlSender.toConnection(shiftReleased.state) as KeyboardState).modifiers)
    }

    @Test
    fun physical_shift_replaces_one_shot_shift() {
        val clock = Clock()
        val machine = KeyboardStateMachine { clock.now() }

        machine.press(KeyboardKey.LEFT_SHIFT)
        clock.advance(60)
        machine.release(KeyboardKey.LEFT_SHIFT)
        assertTrue(machine.isOneShotShift)
        machine.press(KeyboardKey.A)
        machine.press(KeyboardKey.RIGHT_SHIFT)
        // Le Shift physique prend le relais : le one-shot ne doit pas rester collé.
        val state = ControlSender.toConnection(machine.release(KeyboardKey.A).state) as KeyboardState
        assertEquals(0x20, state.modifiers)
        machine.release(KeyboardKey.RIGHT_SHIFT)
        assertFalse(machine.isOneShotShift)
    }

    @Test
    fun fn_layer_remaps_arrows_and_release_all_clears_keys_but_keeps_caps() {
        val machine = KeyboardStateMachine()

        machine.press(KeyboardKey.CAPS_LOCK)
        machine.finishCapsLockTap()
        machine.press(KeyboardKey.FN)
        assertTrue(machine.isFnActive)
        assertEquals(KeyboardKey.HOME, machine.resolve(KeyboardKey.ARROW_LEFT))
        val home = machine.press(KeyboardKey.ARROW_LEFT)
        assertTrue(KeyboardKey.HOME in home.state.pressedKeys)
        assertFalse(KeyboardKey.ARROW_LEFT in home.state.pressedKeys)

        val cleared = machine.releaseAll()
        assertTrue(cleared.state.pressedKeys.isEmpty())
        assertTrue(cleared.capsLocked)
        assertFalse(machine.isFnActive)
    }
}
