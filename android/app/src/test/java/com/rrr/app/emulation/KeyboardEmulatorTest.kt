package com.rrr.app.emulation

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardEmulatorTest {

    @Test
    fun idle_report_is_all_zeros() {
        val emulator = KeyboardEmulator()
        val report = emulator.toHidReport()
        assertEquals(KeyboardEmulator.REPORT_SIZE, report.size)
        assertArrayEquals(ByteArray(8), report)
    }

    @Test
    fun press_and_release_a_key() {
        val emulator = KeyboardEmulator()
        val pressedState = emulator.apply(KeyboardEvent.Press(KeyboardKey.A)) as InputState.Keyboard
        assertTrue(KeyboardKey.A in pressedState.pressedKeys)

        val report = emulator.toHidReport(pressedState)
        assertEquals(0x04, report[2].toInt() and 0xFF)
        assertEquals(0, report[0].toInt())

        val releasedState = emulator.apply(KeyboardEvent.Release(KeyboardKey.A)) as InputState.Keyboard
        assertFalse(KeyboardKey.A in releasedState.pressedKeys)
        assertArrayEquals(ByteArray(8), emulator.toHidReport(releasedState))
    }

    @Test
    fun shift_is_a_modifier_byte_not_a_keycode() {
        val emulator = KeyboardEmulator()
        emulator.apply(KeyboardEvent.Press(KeyboardKey.LEFT_SHIFT))
        val state = emulator.apply(KeyboardEvent.Press(KeyboardKey.DIGIT_1)) as InputState.Keyboard
        val report = emulator.toHidReport(state)
        assertEquals(0x02, report[0].toInt() and 0xFF)
        assertEquals(0x1E, report[2].toInt() and 0xFF)
    }

    @Test
    fun multiple_modifiers_are_combined() {
        val emulator = KeyboardEmulator()
        emulator.apply(KeyboardEvent.Press(KeyboardKey.LEFT_CTRL))
        emulator.apply(KeyboardEvent.Press(KeyboardKey.LEFT_ALT))
        val state = emulator.apply(KeyboardEvent.Press(KeyboardKey.LEFT_GUI)) as InputState.Keyboard
        val report = emulator.toHidReport(state)
        assertEquals(0x01 or 0x04 or 0x08, report[0].toInt() and 0xFF)
    }

    @Test
    fun more_than_six_keys_reports_error_rollover() {
        val emulator = KeyboardEmulator()
        val keys = listOf(
            KeyboardKey.A, KeyboardKey.B, KeyboardKey.C, KeyboardKey.D,
            KeyboardKey.E, KeyboardKey.F, KeyboardKey.G,
        )
        var state: InputState.Keyboard = InputState.Keyboard()
        keys.forEach { key -> state = emulator.apply(KeyboardEvent.Press(key)) as InputState.Keyboard }
        val report = emulator.toHidReport(state)
        for (i in 2 until 8) {
            assertEquals(KeyboardEmulator.ERROR_ROLL_OVER, report[i].toInt() and 0xFF)
        }
    }

    @Test
    fun release_all_clears_keys_and_modifiers() {
        val emulator = KeyboardEmulator()
        emulator.apply(KeyboardEvent.Press(KeyboardKey.LEFT_SHIFT))
        emulator.apply(KeyboardEvent.Press(KeyboardKey.K))
        val state = emulator.releaseAll() as InputState.Keyboard
        assertTrue(state.pressedKeys.isEmpty())
        assertArrayEquals(ByteArray(8), emulator.toHidReport(state))
    }

    @Test
    fun release_all_event_clears_state() {
        val emulator = KeyboardEmulator()
        emulator.apply(KeyboardEvent.Press(KeyboardKey.SPACE))
        val state = emulator.apply(KeyboardEvent.ReleaseAll) as InputState.Keyboard
        assertTrue(state.pressedKeys.isEmpty())
    }

    @Test
    fun special_key_usages_match_hid_boot_keyboard() {
        assertEquals(0x28, KeyboardKey.ENTER.usage)
        assertEquals(0x29, KeyboardKey.ESC.usage)
        assertEquals(0x2A, KeyboardKey.BACKSPACE.usage)
        assertEquals(0x2B, KeyboardKey.TAB.usage)
        assertEquals(0x2C, KeyboardKey.SPACE.usage)
        assertEquals(0x4C, KeyboardKey.DELETE.usage)
        assertEquals(0x52, KeyboardKey.ARROW_UP.usage)
        assertEquals(0x50, KeyboardKey.ARROW_LEFT.usage)
        assertEquals(0x3A, KeyboardKey.F1.usage)
        assertEquals(0x45, KeyboardKey.F12.usage)
        assertEquals(0x46, KeyboardKey.PRINT_SCREEN.usage)
        assertEquals(0x64, KeyboardKey.NON_US_BACKSLASH.usage)
    }
}
