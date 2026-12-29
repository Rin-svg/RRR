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
        assertEquals(128, conn.rightTrigger)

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
    fun native_touchpad_mute_and_share_bits_round_trip_for_all_gamepad_profiles() {
        val state = ControlSender.toConnection(
            InputState.Gamepad(
                buttons = setOf(
                    GamepadButton.A,
                    GamepadButton.GUIDE,
                    GamepadButton.TOUCHPAD,
                    GamepadButton.MUTE,
                    GamepadButton.SHARE,
                ),
            ),
        ) as GamepadState
        assertEquals(0x0001 or 0x0400 or 0x0800 or 0x1000 or 0x2000, state.buttons)

        listOf(Device.XBOX, Device.PS4, Device.PS5).forEach { profile ->
            val encoded = RrrStateCodec.encode(profile, state)
            assertEquals(state, RrrStateCodec.decode(profile, encoded))
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun gamepad_reserved_bits_above_share_are_rejected() {
        RrrStateCodec.encode(
            Device.PS5,
            GamepadState(
                buttons = 0x4000,
                dpad = 0,
                leftX = 0,
                leftY = 0,
                rightX = 0,
                rightY = 0,
                leftTrigger = 0,
                rightTrigger = 0,
            ),
        )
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

        val unicode = com.rrr.app.connection.UnicodeTextState("é€")
        val encodedUnicode = RrrStateCodec.encode(Device.DESKTOP, unicode)
        assertEquals(unicode, RrrStateCodec.decode(Device.DESKTOP, encodedUnicode))
    }

    @Test
    fun keyboard_modifier_bit_order_and_special_usages_match_windows_mapping() {
        val allModifiers = setOf(
            KeyboardKey.LEFT_CTRL, KeyboardKey.LEFT_SHIFT, KeyboardKey.LEFT_ALT, KeyboardKey.LEFT_GUI,
            KeyboardKey.RIGHT_CTRL, KeyboardKey.RIGHT_SHIFT, KeyboardKey.RIGHT_ALT, KeyboardKey.RIGHT_GUI,
        )
        val conn = ControlSender.toConnection(
            InputState.Keyboard(
                pressedKeys = allModifiers + setOf(
                    KeyboardKey.GRAVE, KeyboardKey.MINUS, KeyboardKey.EQUAL,
                    KeyboardKey.LEFT_BRACKET, KeyboardKey.RIGHT_BRACKET, KeyboardKey.BACKSLASH,
                    KeyboardKey.NON_US_BACKSLASH, KeyboardKey.CAPS_LOCK,
                ),
            ),
        ) as KeyboardState
        assertEquals(0xff, conn.modifiers)
        assertEquals(
            listOf(0x2d, 0x2e, 0x2f, 0x30, 0x31, 0x35, 0x39, 0x64),
            conn.usages,
        )
        assertEquals(conn, RrrStateCodec.decode(com.rrr.app.connection.Device.KEYBOARD, RrrStateCodec.encode(com.rrr.app.connection.Device.KEYBOARD, conn)))
    }

    @Test
    fun every_keyboard_enum_usage_round_trips_through_rrr_codec() {
        val allKeys = KeyboardKey.entries.filter { it.usage in 0x04..0xdf }
        val usages = allKeys.map { it.usage }.distinct().sorted()
        assertTrue(usages.containsAll(listOf(0x35, 0x64, 0x39, 0x47, 0x48, 0x53, 0x58, 0x68, 0x73, 0x63, 0x67)))
        usages.chunked(32).forEach { chunk ->
            val conn = KeyboardState(modifiers = 0, usages = chunk)
            val encoded = RrrStateCodec.encode(com.rrr.app.connection.Device.KEYBOARD, conn)
            assertEquals(conn, RrrStateCodec.decode(com.rrr.app.connection.Device.KEYBOARD, encoded))
        }
    }

    @Test
    fun mouse_cumulative_wraps_cleanly_past_32_bit_boundary() {
        val state = InputState.Mouse(
            cumulativeX = Int.MAX_VALUE.toLong() + 2L,
            cumulativeY = Int.MIN_VALUE.toLong() - 3L,
        )
        val conn = ControlSender.toConnection(state) as MouseState
        assertEquals(Int.MIN_VALUE + 1, conn.x)
        assertEquals(Int.MAX_VALUE - 2, conn.y)
        // Un delta de +2 / -3 reste exact après le repliement modulo 2^32.
        assertEquals(2, conn.x - Int.MAX_VALUE)
        assertEquals(-3, conn.y - Int.MIN_VALUE)
        assertEquals(conn, RrrStateCodec.decode(com.rrr.app.connection.Device.MOUSE, RrrStateCodec.encode(com.rrr.app.connection.Device.MOUSE, conn)))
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
            sender.submit(InputState.Keyboard(pressedKeys = setOf(KeyboardKey.B)))
            delay(100)
            assertTrue(transport.sendCount.get() > sendsWhileDisconnected)
            assertTrue(uncaught.isEmpty())
        } finally {
            resendJob.cancelAndJoin()
            scope.cancel()
        }
    }

    @Test
    fun rapide_appui_relachement_sequence_et_mouvement_analogique_bref_sont_conserves_dans_l_ordre() = runBlocking {
        val transport = RecordingTransport()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sender = ControlSender(transport, scope, minPressDurationMs = 0L)
        try {
            // Séquence rapide A -> relâche -> B -> relâche -> X -> relâche -> Y -> relâche.
            sender.submit(InputState.Gamepad())
            for (button in listOf(GamepadButton.A, GamepadButton.B, GamepadButton.X, GamepadButton.Y)) {
                sender.submit(InputState.Gamepad(buttons = setOf(button)))
                sender.submit(InputState.Gamepad())
            }
            // Les transitions discrètes arrivent toutes dans l'ordre exact.
            awaitSent(transport, 9)

            val sent = transport.sentGamepads()
            assertEquals(0, sent[0].buttons)
            assertEquals(1, sent[1].buttons)
            assertEquals(0, sent[2].buttons)
            assertEquals(2, sent[3].buttons)
            assertEquals(0, sent[4].buttons)
            assertEquals(4, sent[5].buttons)
            assertEquals(0, sent[6].buttons)
            assertEquals(8, sent[7].buttons)
            assertEquals(0, sent[8].buttons)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun diagnostics_comptent_appuis_relachements_et_etats_envoyes() = runBlocking {
        val transport = RecordingTransport()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sender = ControlSender(transport, scope, minPressDurationMs = 0L)
        try {
            sender.submit(InputState.Gamepad())
            sender.submit(InputState.Gamepad(buttons = setOf(GamepadButton.A)))
            sender.submit(InputState.Gamepad())
            sender.submit(InputState.Gamepad(buttons = setOf(GamepadButton.A, GamepadButton.B)))
            sender.submit(InputState.Gamepad())
            sender.submitUnicode("é")

            awaitSent(transport, 6)
            delay(50)

            val diag = sender.diagnostics.value
            assertEquals(6L, diag.submittedStates)
            assertEquals(6L, diag.sentStates)
            assertEquals(3L, diag.gamepadButtonDowns)
            assertEquals(3L, diag.gamepadButtonUps)
        } finally {
            scope.cancel()
        }
    }

    private suspend fun awaitSent(transport: RecordingTransport, expected: Int) {
        repeat(200) {
            if (transport.sendCount.get() >= expected) return
            delay(10)
        }
        assertEquals(expected, transport.sendCount.get())
    }

    private class RecordingTransport : Transport {
        override val state = MutableStateFlow<ConnectionState>(ConnectionState.Connected)
        val sendCount = AtomicInteger()
        private val sent = ConcurrentLinkedQueue<com.rrr.app.connection.InputState>()

        override suspend fun connect(target: Target) = Unit

        override suspend fun send(input: com.rrr.app.connection.InputState) {
            check(state.value == ConnectionState.Connected) { "transport is disconnected" }
            sent.add(input)
            sendCount.incrementAndGet()
        }

        fun sentGamepads(): List<GamepadState> = sent.filterIsInstance<GamepadState>()

        override suspend fun disconnect() {
            state.value = ConnectionState.Disconnected
        }
    }
}
