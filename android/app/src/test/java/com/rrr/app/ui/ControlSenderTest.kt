package com.rrr.app.ui

import com.rrr.app.connection.Device
import com.rrr.app.connection.GamepadState
import com.rrr.app.connection.KeyboardState
import com.rrr.app.connection.MouseState
import com.rrr.app.connection.protocol.RrrStateCodec
import com.rrr.app.emulation.GamepadButton
import com.rrr.app.emulation.InputState
import com.rrr.app.emulation.KeyboardKey
import com.rrr.app.emulation.MouseButton
import com.rrr.app.emulation.Stick
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Verifies exact wire compatibility between Rayan's emulation states and
 * Rafael's RrrStateCodec / docs/protocole.md.
 */
class ControlSenderTest {

    @Test
    fun neutral_gamepad_encodes_with_dpad_zero_and_round_trips_codec() {
        val conn = ControlSender.toConnection(InputState.Gamepad()) as GamepadState
        assertEquals(0, conn.dpad)
        assertEquals(0, conn.buttons)
        assertEquals(0.toShort(), conn.leftX)
        assertEquals(0.toShort(), conn.leftY)

        val encoded = RrrStateCodec.encode(Device.XBOX, conn)
        assertEquals(conn, RrrStateCodec.decode(Device.XBOX, encoded))
    }

    @Test
    fun gamepad_axes_dpad_and_system_buttons_match_rrr_protocol() {
        // Y negative = UP in both InputState and RRR protocol (docs/protocole.md).
        val upStick = InputState.Gamepad(
            buttons = setOf(
                GamepadButton.DPAD_UP,
                GamepadButton.LS,
                GamepadButton.RS,
                GamepadButton.GUIDE,
            ),
            leftStick = Stick.of(0f, -1f),
            rightStick = Stick.of(1f, 0f),
            leftTrigger = 1f,
            rightTrigger = 0.5f,
        )
        val conn = ControlSender.toConnection(upStick) as GamepadState
        assertEquals(1, conn.dpad)
        assertEquals(0x0100 or 0x0200 or 0x0400, conn.buttons)
        assertEquals((-32767).toShort(), conn.leftY)
        assertEquals(32767.toShort(), conn.rightX)
        assertEquals(255, conn.leftTrigger)
        assertEquals(127, conn.rightTrigger)

        // All 8 directional DPAD values match docs/protocole.md
        val cases = listOf(
            setOf(GamepadButton.DPAD_UP) to 1,
            setOf(GamepadButton.DPAD_UP, GamepadButton.DPAD_RIGHT) to 2,
            setOf(GamepadButton.DPAD_RIGHT) to 3,
            setOf(GamepadButton.DPAD_DOWN, GamepadButton.DPAD_RIGHT) to 4,
            setOf(GamepadButton.DPAD_DOWN) to 5,
            setOf(GamepadButton.DPAD_DOWN, GamepadButton.DPAD_LEFT) to 6,
            setOf(GamepadButton.DPAD_LEFT) to 7,
            setOf(GamepadButton.DPAD_UP, GamepadButton.DPAD_LEFT) to 8,
        )
        cases.forEach { (btns, expected) ->
            val state = ControlSender.toConnection(InputState.Gamepad(buttons = btns)) as GamepadState
            assertEquals("btns=$btns", expected, state.dpad)
            RrrStateCodec.encode(Device.PS5, state)
        }
    }

    @Test
    fun keyboard_filters_fn_zero_usage_and_round_trips_codec() {
        val state = InputState.Keyboard(
            pressedKeys = setOf(KeyboardKey.LEFT_CTRL, KeyboardKey.FN, KeyboardKey.F5, KeyboardKey.A),
        )
        val conn = ControlSender.toConnection(state) as KeyboardState
        assertEquals(0x01, conn.modifiers)
        assertEquals(listOf(KeyboardKey.A.usage, KeyboardKey.F5.usage), conn.usages)

        val encoded = RrrStateCodec.encode(Device.KEYBOARD, conn)
        assertEquals(conn, RrrStateCodec.decode(Device.KEYBOARD, encoded))
    }

    @Test
    fun mouse_sends_cumulative_wheel_values_and_round_trips_codec() {
        val state = InputState.Mouse(
            buttons = setOf(MouseButton.LEFT, MouseButton.FORWARD),
            deltaX = 5,
            deltaY = -2,
            wheel = 1,
            horizontalWheel = -1,
            cumulativeX = 120,
            cumulativeY = -45,
            cumulativeWheelVertical = 7,
            cumulativeWheelHorizontal = -3,
        )
        val conn = ControlSender.toConnection(state) as MouseState
        assertEquals(120, conn.x)
        assertEquals(-45, conn.y)
        assertEquals(7, conn.wheelVertical)
        assertEquals(-3, conn.wheelHorizontal)
        assertEquals(MouseButton.LEFT.hidBit or MouseButton.FORWARD.hidBit, conn.buttons)

        val encoded = RrrStateCodec.encode(Device.MOUSE, conn)
        assertEquals(conn, RrrStateCodec.decode(Device.MOUSE, encoded))
    }
}
