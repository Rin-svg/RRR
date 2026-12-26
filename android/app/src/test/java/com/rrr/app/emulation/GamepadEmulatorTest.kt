package com.rrr.app.emulation

import com.rrr.app.compatibility.Device
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GamepadEmulatorTest {

    @Test
    fun arcade_stick_is_emulated_as_xbox_by_default_and_ps4_with_ps4_profile() {
        val xbox = GamepadEmulator(Device.ARCADE)
        assertEquals(Device.ARCADE, xbox.device)
        assertEquals(20, xbox.toHidReport().size)

        val ps4 = GamepadEmulator(Device.ARCADE, profile = Device.PS4)
        val report = ps4.toHidReport()
        assertEquals(64, report.size)
        assertEquals(0x01, report[0].toInt() and 0xFF)

        assertThrows(IllegalArgumentException::class.java) { GamepadEmulator(Device.ARCADE, Device.ARCADE) }
        assertThrows(IllegalArgumentException::class.java) { GamepadEmulator(Device.KEYBOARD) }
    }

    @Test
    fun arcade_stick_buttons_lt_rt_and_dpad_reach_the_xbox_report() {
        val emulator = GamepadEmulator(Device.ARCADE)
        emulator.apply(GamepadEvent.ButtonDown(GamepadButton.X))
        emulator.apply(GamepadEvent.ButtonDown(GamepadButton.BACK))
        emulator.apply(GamepadEvent.ButtonDown(GamepadButton.START))
        emulator.apply(GamepadEvent.ButtonDown(GamepadButton.DPAD_DOWN))
        emulator.apply(GamepadEvent.ButtonDown(GamepadButton.DPAD_RIGHT))
        emulator.apply(GamepadEvent.LeftTrigger(1f))
        val state = emulator.apply(GamepadEvent.RightTrigger(1f)) as InputState.Gamepad
        val report = emulator.toHidReport(state)

        // X + LB? non : X (0x04), BACK (0x40), START (0x80) dans l'octet bas
        assertEquals(0xC4, report[2].toInt() and 0xFF)
        // DPAD_DOWN (0x10) + DPAD_RIGHT (0x40) dans l'octet haut
        assertEquals(0x50, report[3].toInt() and 0xFF)
        // LT et RT numériques = 255
        assertEquals(0xFF.toByte(), report[4])
        assertEquals(0xFF.toByte(), report[5])
    }

    @Test
    fun stick_vector_is_clamped_to_unit_circle() {
        val inside = Stick.of(0.6f, 0.8f)
        assertEquals(0.6f, inside.x, 0.0001f)
        assertEquals(0.8f, inside.y, 0.0001f)

        val clamped = Stick.of(2f, 0f)
        assertEquals(1f, clamped.x, 0.0001f)
        assertEquals(0f, clamped.y, 0.0001f)

        val diagonal = Stick.of(1f, 1f)
        val length = kotlin.math.sqrt(diagonal.x * diagonal.x + diagonal.y * diagonal.y)
        assertEquals(1f, length, 0.0001f)
        assertEquals(0.7071f, diagonal.x, 0.0001f)
        assertEquals(0.7071f, diagonal.y, 0.0001f)
    }

    @Test
    fun xbox_report_contains_buttons_sticks_and_triggers() {
        val emulator = GamepadEmulator(Device.XBOX)
        emulator.apply(GamepadEvent.ButtonDown(GamepadButton.A))
        emulator.apply(GamepadEvent.ButtonDown(GamepadButton.DPAD_UP))
        emulator.apply(GamepadEvent.LeftTrigger(1f))
        val state = emulator.apply(GamepadEvent.LeftStick(0.5f, 0f)) as InputState.Gamepad
        val report = emulator.toHidReport(state)

        assertEquals(20, report.size)
        assertEquals(0x14, report[1].toInt() and 0xFF)
        // A = 0x01 dans l'octet bas, DPAD_UP = 0x08 dans l'octet haut
        assertEquals(0x01, report[2].toInt() and 0xFF)
        assertEquals(0x08, report[3].toInt() and 0xFF)
        assertEquals(0xFF.toByte(), report[4])
        assertEquals(0x00.toByte(), report[5])
        // LX = 0.5 -> 16384 = 0x4000 (little-endian)
        assertEquals(0x00, report[6].toInt() and 0xFF)
        assertEquals(0x40, report[7].toInt() and 0xFF)

        // LY vers le haut (-1) -> +32767 = 0x7FFF (little-endian)
        val upState = emulator.apply(GamepadEvent.LeftStick(0f, -1f)) as InputState.Gamepad
        val upReport = emulator.toHidReport(upState)
        assertEquals(0xFF, upReport[8].toInt() and 0xFF)
        assertEquals(0x7F, upReport[9].toInt() and 0xFF)
    }

    @Test
    fun ps4_report_uses_playstation_layout() {
        val emulator = GamepadEmulator(Device.PS4)
        emulator.apply(GamepadEvent.ButtonDown(GamepadButton.A))
        emulator.apply(GamepadEvent.ButtonDown(GamepadButton.LB))
        emulator.apply(GamepadEvent.ButtonDown(GamepadButton.GUIDE))
        emulator.apply(GamepadEvent.ButtonDown(GamepadButton.TOUCHPAD))
        emulator.apply(GamepadEvent.LeftTrigger(1f))
        val state = emulator.apply(GamepadEvent.RightTrigger(0.5f)) as InputState.Gamepad
        val report = emulator.toHidReport(state)

        assertEquals(64, report.size)
        assertEquals(0x01, report[0].toInt() and 0xFF)
        // Sticks au repos = 128
        assertEquals(128, report[1].toInt() and 0xFF)
        assertEquals(128, report[2].toInt() and 0xFF)
        assertEquals(128, report[3].toInt() and 0xFF)
        assertEquals(128, report[4].toInt() and 0xFF)
        // Croix basse relâchée (8) + croix (0x20) = 0x28
        assertEquals(0x28, report[5].toInt() and 0xFF)
        // L1 en bit 0
        assertEquals(0x01, report[6].toInt() and 0x01)
        // PS (0x01) + touchpad (0x02)
        assertEquals(0x03, report[7].toInt() and 0xFF)
        // Gâchettes analogiques
        assertEquals(0xFF.toByte(), report[8])
        assertEquals(0x80.toByte(), report[9])
    }

    @Test
    fun ps5_report_uses_dualsense_layout_and_increments_sequence() {
        val emulator = GamepadEmulator(Device.PS5)
        emulator.apply(GamepadEvent.ButtonDown(GamepadButton.B))
        emulator.apply(GamepadEvent.ButtonDown(GamepadButton.RB))
        emulator.apply(GamepadEvent.ButtonDown(GamepadButton.MUTE))
        emulator.apply(GamepadEvent.ButtonDown(GamepadButton.DPAD_DOWN))
        val state = emulator.apply(GamepadEvent.LeftTrigger(0.5f)) as InputState.Gamepad

        val first = emulator.toHidReport(state)
        val second = emulator.toHidReport(state)

        assertEquals(64, first.size)
        assertEquals(0x01, first[0].toInt() and 0xFF)
        assertEquals((0.5f * 255).let { (it + 0.5f).toInt() }, first[5].toInt() and 0xFF)
        assertEquals(0, first[7].toInt())
        assertEquals(1, second[7].toInt())
        // Croix basse = 4 (bas) + rond (0x40) = 0x44
        assertEquals(0x44, first[8].toInt() and 0xFF)
        // R1 en bit 1
        assertEquals(0x02, first[9].toInt() and 0x02)
        // Muet en bit 2
        assertEquals(0x04, first[10].toInt() and 0x04)
    }

    @Test
    fun hat_matches_diagonal_directions() {
        val emulator = GamepadEmulator(Device.PS4)
        emulator.apply(GamepadEvent.ButtonDown(GamepadButton.DPAD_UP))
        val state = emulator.apply(GamepadEvent.ButtonDown(GamepadButton.DPAD_RIGHT)) as InputState.Gamepad
        val report = emulator.toHidReport(state)
        assertEquals(1, report[5].toInt() and 0x0F)
    }

    @Test
    fun release_all_resets_buttons_sticks_and_triggers() {
        val emulator = GamepadEmulator(Device.PS5)
        emulator.apply(GamepadEvent.ButtonDown(GamepadButton.A))
        emulator.apply(GamepadEvent.LeftStick(1f, 0f))
        emulator.apply(GamepadEvent.RightTrigger(1f))
        val state = emulator.releaseAll() as InputState.Gamepad
        assertTrue(state.buttons.isEmpty())
        assertEquals(Stick.CENTER, state.leftStick)
        assertEquals(Stick.CENTER, state.rightStick)
        assertEquals(0f, state.leftTrigger, 0f)
        assertEquals(0f, state.rightTrigger, 0f)
    }
}
