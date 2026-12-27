package com.rrr.app.emulation

import com.rrr.app.compatibility.Device
import com.rrr.app.ui.ControlSender
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArcadeStickTest {

    @Test
    fun lever_rests_in_center_below_the_microswitch_threshold() {
        assertEquals(Stick.CENTER, ArcadeStick.hold(0f, 0f))
        assertEquals(Stick.CENTER, ArcadeStick.hold(0.2f, -0.2f))
        assertEquals(Stick.CENTER, ArcadeStick.hold(0.37f, 0f))
        assertEquals(-1, ArcadeStick.octantOf(0f, 0f))
    }

    @Test
    fun lever_engages_eight_digital_directions() {
        val cases = listOf(
            Triple(1f, 0f, Stick(1f, 0f)),                 // Est
            Triple(0.7f, 0.7f, Stick(0.7071f, 0.7071f)),   // Sud-Est
            Triple(0f, 1f, Stick(0f, 1f)),                 // Sud
            Triple(-0.7f, 0.7f, Stick(-0.7071f, 0.7071f)), // Sud-Ouest
            Triple(-1f, 0f, Stick(-1f, 0f)),               // Ouest
            Triple(-0.7f, -0.7f, Stick(-0.7071f, -0.7071f)), // Nord-Ouest
            Triple(0f, -1f, Stick(0f, -1f)),               // Nord
            Triple(0.7f, -0.7f, Stick(0.7071f, -0.7071f)), // Nord-Est
        )
        cases.forEach { (x, y, expected) ->
            val hold = ArcadeStick.hold(x, y)
            assertEquals(expected.x, hold.x, 0.0005f)
            assertEquals(expected.y, hold.y, 0.0005f)
        }
    }

    @Test
    fun lever_rounds_angles_to_the_octagonal_gate() {
        // Un doigt presque au Nord (10° vers l'Est) reste Nord.
        val nearNorth = ArcadeStick.hold(0.17f, -1f)
        assertEquals(0f, nearNorth.x, 0.0005f)
        assertEquals(-1f, nearNorth.y, 0.0005f)
        // À 30° le microswitch Sud-Est s'enclenche.
        val diagonal = ArcadeStick.hold(0.9f, 0.5f)
        assertEquals(0.7071f, diagonal.x, 0.001f)
        assertEquals(0.7071f, diagonal.y, 0.001f)
        // Un mouvement lent sous le seuil ne déclenche rien.
        assertEquals(Stick.CENTER, ArcadeStick.hold(0.05f, -0.3f))
        // La portée pleine reste numérique, même en biais : Nord.
        assertEquals(Stick(0f, -1f), ArcadeStick.hold(0.3f, -1f))
    }

    @Test
    fun direction_octants_follow_the_gate_labels() {
        val dirs = listOf(
            1f to 0f, 0.7f to 0.7f, 0f to 1f, -0.7f to 0.7f,
            -1f to 0f, -0.7f to -0.7f, 0f to -1f, 0.7f to -0.7f,
        )
        dirs.forEachIndexed { index, (x, y) ->
            assertEquals(index, ArcadeStick.octantOf(x, y))
        }
    }

    @Test
    fun dpad_values_match_the_rrr_protocol() {
        val cases = listOf(
            Stick.CENTER to 0,
            Stick(0f, -1f) to 1,
            Stick(0.7071f, -0.7071f) to 2,
            Stick(1f, 0f) to 3,
            Stick(0.7071f, 0.7071f) to 4,
            Stick(0f, 1f) to 5,
            Stick(-0.7071f, 0.7071f) to 6,
            Stick(-1f, 0f) to 7,
            Stick(-0.7071f, -0.7071f) to 8,
        )
        cases.forEach { (direction, expected) ->
            assertEquals(expected, ArcadeStick.dpad(direction))
        }
        assertEquals(emptySet<GamepadButton>(), ArcadeStick.dpadButtons(0))
        assertEquals(setOf(GamepadButton.DPAD_UP, GamepadButton.DPAD_LEFT), ArcadeStick.dpadButtons(8))
        assertEquals(
            setOf(GamepadButton.DPAD_DOWN, GamepadButton.DPAD_RIGHT),
            ArcadeStick.dpadButtons(4),
        )
    }

    @Test
    fun arcade_lever_drives_both_dpad_and_left_stick_on_the_wire() {
        val emulator = GamepadEmulator(Device.ARCADE)
        val hold = ArcadeStick.hold(-0.8f, -0.8f)
        ArcadeStick.dpadButtons(ArcadeStick.dpad(hold)).forEach {
            emulator.apply(GamepadEvent.ButtonDown(it))
        }
        val state = emulator.apply(GamepadEvent.LeftStick(hold.x, hold.y)) as InputState.Gamepad

        val wire = ControlSender.toConnection(state) as com.rrr.app.connection.GamepadState
        assertEquals(8, wire.dpad) // haut-gauche
        assertEquals(0, wire.buttons) // la croix passe par le champ dpad du protocole
        assertEquals((-23169).toShort(), wire.leftX)
        assertEquals((-23169).toShort(), wire.leftY)
    }

    @Test
    fun arcade_profile_sends_its_own_device_code() {
        assertEquals(
            com.rrr.app.connection.Device.ARCADE_XBOX,
            com.rrr.app.ui.ArcadeProfile.XBOX.toConnectionDevice(),
        )
        assertEquals(
            com.rrr.app.connection.Device.ARCADE_PS4,
            com.rrr.app.ui.ArcadeProfile.PS4.toConnectionDevice(),
        )
    }

    @Test
    fun arcade_triggers_are_digital() {
        val emulator = GamepadEmulator(Device.ARCADE, profile = Device.PS4)
        val state = emulator.apply(GamepadEvent.LeftTrigger(1f)) as InputState.Gamepad
        val wire = ControlSender.toConnection(state) as com.rrr.app.connection.GamepadState
        assertEquals(255, wire.leftTrigger)
        assertEquals(0, wire.rightTrigger)
        assertTrue(state.buttons.isEmpty())
    }
}
