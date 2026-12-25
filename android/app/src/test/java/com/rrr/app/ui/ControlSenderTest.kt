package com.rrr.app.ui

import com.rrr.app.connection.Device
import com.rrr.app.connection.ConnectionState
import com.rrr.app.connection.GamepadState
import com.rrr.app.connection.KeyboardState
import com.rrr.app.connection.MouseState
import com.rrr.app.connection.Target
import com.rrr.app.connection.Transport
import com.rrr.app.connection.protocol.RrrStateCodec
import com.rrr.app.emulation.GamepadButton
import com.rrr.app.emulation.InputState
import com.rrr.app.emulation.KeyboardKey
import com.rrr.app.emulation.MouseButton
import com.rrr.app.emulation.Stick
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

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

    @Test
    fun sender_waits_through_disconnect_and_resumes_without_crashing() = runBlocking {
        val transport = RecordingTransport()
        val uncaught = ConcurrentLinkedQueue<Throwable>()
        val scope = CoroutineScope(
            SupervisorJob() + Dispatchers.Default +
                CoroutineExceptionHandler { _, exception -> uncaught.add(exception) },
        )
        val sender = ControlSender(transport, scope)
        val resendJob = scope.launch { sender.resendLoop() }
        try {
            sender.submit(InputState.Keyboard(pressedKeys = setOf(KeyboardKey.A)))
            delay(100)
            assertTrue(transport.sendCount.get() > 0)

            transport.state.value = ConnectionState.Disconnected
            delay(100)
            val sendsWhileDisconnected = transport.sendCount.get()
            sender.submit(InputState.Keyboard())
            delay(100)
            assertEquals(sendsWhileDisconnected, transport.sendCount.get())
            assertTrue(uncaught.isEmpty())

            transport.state.value = ConnectionState.Connected
            delay(100)
            assertTrue(transport.sendCount.get() > sendsWhileDisconnected)
            assertTrue(uncaught.isEmpty())
        } finally {
            resendJob.cancelAndJoin()
            scope.cancel()
        }
    }

    private class RecordingTransport : Transport {
        override val state = MutableStateFlow<ConnectionState>(ConnectionState.Connected)
        val sendCount = AtomicInteger()

        override suspend fun connect(target: Target) = Unit

        override suspend fun send(input: com.rrr.app.connection.InputState) {
            check(state.value == ConnectionState.Connected) { "transport is disconnected" }
            sendCount.incrementAndGet()
        }

        override suspend fun disconnect() {
            state.value = ConnectionState.Disconnected
        }
    }
}
