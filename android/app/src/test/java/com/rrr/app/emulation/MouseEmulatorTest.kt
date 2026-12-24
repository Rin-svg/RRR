package com.rrr.app.emulation

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MouseEmulatorTest {

    @Test
    fun move_updates_delta_and_cumulative_position() {
        val emulator = MouseEmulator()
        val first = emulator.apply(MouseEvent.Move(10, -4)) as InputState.Mouse
        assertEquals(10, first.deltaX)
        assertEquals(-4, first.deltaY)
        assertEquals(10L, first.cumulativeX)
        assertEquals(-4L, first.cumulativeY)

        val second = emulator.apply(MouseEvent.Move(-3, 8)) as InputState.Mouse
        assertEquals(-3, second.deltaX)
        assertEquals(8, second.deltaY)
        assertEquals(7L, second.cumulativeX)
        assertEquals(4L, second.cumulativeY)
    }

    @Test
    fun buttons_are_combined_in_the_hid_report() {
        val emulator = MouseEmulator()
        emulator.apply(MouseEvent.ButtonDown(MouseButton.LEFT))
        val state = emulator.apply(MouseEvent.ButtonDown(MouseButton.RIGHT)) as InputState.Mouse
        val report = emulator.toHidReport(state)
        assertEquals(4, report.size)
        assertEquals(0x03, report[0].toInt() and 0xFF)
        assertTrue(MouseButton.LEFT in state.buttons)
        assertTrue(MouseButton.RIGHT in state.buttons)

        val afterUp = emulator.apply(MouseEvent.ButtonUp(MouseButton.LEFT)) as InputState.Mouse
        assertEquals(0x02, emulator.toHidReport(afterUp)[0].toInt() and 0xFF)
    }

    @Test
    fun hid_report_clamps_axes_to_signed_byte() {
        val emulator = MouseEmulator()
        val big = emulator.apply(MouseEvent.Move(500, -500)) as InputState.Mouse
        val report = emulator.toHidReport(big)
        assertEquals(127.toByte(), report[1])
        assertEquals((-127).toByte(), report[2])

        val scrolled = emulator.apply(MouseEvent.Scroll(300)) as InputState.Mouse
        assertEquals(127.toByte(), emulator.toHidReport(scrolled)[3])
    }

    @Test
    fun scroll_keeps_pressed_buttons() {
        val emulator = MouseEmulator()
        emulator.apply(MouseEvent.ButtonDown(MouseButton.MIDDLE))
        val state = emulator.apply(MouseEvent.Scroll(2)) as InputState.Mouse
        assertEquals(2, state.wheel)
        assertEquals(setOf(MouseButton.MIDDLE), state.buttons)
    }

    @Test
    fun release_all_clears_buttons_and_keeps_cumulative_position() {
        val emulator = MouseEmulator()
        emulator.apply(MouseEvent.Move(15, 25))
        emulator.apply(MouseEvent.ButtonDown(MouseButton.LEFT))
        val state = emulator.releaseAll() as InputState.Mouse
        assertTrue(state.buttons.isEmpty())
        assertEquals(15L, state.cumulativeX)
        assertEquals(25L, state.cumulativeY)
        assertArrayEquals(byteArrayOf(0, 0, 0, 0), emulator.toHidReport(state))
    }

    @Test
    fun release_all_event_clears_buttons() {
        val emulator = MouseEmulator()
        emulator.apply(MouseEvent.ButtonDown(MouseButton.RIGHT))
        val state = emulator.apply(MouseEvent.ReleaseAll) as InputState.Mouse
        assertTrue(state.buttons.isEmpty())
    }

    @Test
    fun horizontal_and_vertical_scroll_accumulate_across_events_and_release() {
        val emulator = MouseEmulator()
        val s1 = emulator.apply(MouseEvent.Scroll(steps = 2, horizontalSteps = -1)) as InputState.Mouse
        assertEquals(2, s1.wheel)
        assertEquals(-1, s1.horizontalWheel)
        assertEquals(2L, s1.cumulativeWheelVertical)
        assertEquals(-1L, s1.cumulativeWheelHorizontal)

        val s2 = emulator.apply(MouseEvent.Scroll(steps = -3, horizontalSteps = 4)) as InputState.Mouse
        assertEquals(-3, s2.wheel)
        assertEquals(4, s2.horizontalWheel)
        assertEquals(-1L, s2.cumulativeWheelVertical)
        assertEquals(3L, s2.cumulativeWheelHorizontal)

        val released = emulator.releaseAll() as InputState.Mouse
        assertEquals(-1L, released.cumulativeWheelVertical)
        assertEquals(3L, released.cumulativeWheelHorizontal)
    }
}
