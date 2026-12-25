package com.rrr.app.connection.protocol

import com.rrr.app.connection.Device
import com.rrr.app.connection.GamepadState
import com.rrr.app.connection.KeyboardState
import com.rrr.app.connection.MouseState
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RrrStateCodecTest {
    @Test
    fun encodesSharedKeyboardVectorCanonically() {
        val expected = vector("state-keyboard-two-keys").getString("payloadHex").decodeHex()
        val actual = RrrStateCodec.encode(
            Device.KEYBOARD,
            KeyboardState(modifiers = 2, usages = listOf(5, 4)),
        )

        assertEquals(expected.toList(), actual.toList())
        assertEquals(
            KeyboardState(modifiers = 2, usages = listOf(4, 5)),
            RrrStateCodec.decode(Device.KEYBOARD, actual),
        )
    }

    @Test
    fun encodesSharedCumulativeMouseVector() {
        val expected = vector("state-mouse-cumulative").getString("payloadHex").decodeHex()
        val actual = RrrStateCodec.encode(
            Device.MOUSE,
            MouseState(
                buttons = 1,
                x = 1000,
                y = -500,
                wheelVertical = 120,
                wheelHorizontal = -120,
            ),
        )

        assertEquals(expected.toList(), actual.toList())
        assertEquals(
            MouseState(1, 1000, -500, 120, -120),
            RrrStateCodec.decode(Device.MOUSE, actual),
        )
    }

    @Test
    fun encodesKeyboardAndMouseStatesForDesktopSessions() {
        val keyboard = KeyboardState(modifiers = 2, usages = listOf(4, 5))
        val encodedKeyboard = RrrStateCodec.encode(Device.DESKTOP, keyboard)
        assertEquals(listOf(1, 1, 2, 2, 4, 5), encodedKeyboard.map { it.toInt() and 0xff })
        assertEquals(keyboard.copy(usages = listOf(4, 5)), RrrStateCodec.decode(Device.DESKTOP, encodedKeyboard))

        val mouse = MouseState(1, 1000, -500, 120, -120)
        val encodedMouse = RrrStateCodec.encode(Device.DESKTOP, mouse)
        assertEquals(1, encodedMouse[0].toInt())
        assertEquals(2, encodedMouse[1].toInt())
        assertEquals(mouse, RrrStateCodec.decode(Device.DESKTOP, encodedMouse))
    }

    @Test
    fun encodesSharedGamepadBoundaryVector() {
        val expected = vector("state-gamepad-boundaries").getString("payloadHex").decodeHex()
        val actual = RrrStateCodec.encode(
            Device.XBOX,
            GamepadState(
                buttons = 0x15,
                dpad = 2,
                leftX = Short.MIN_VALUE,
                leftY = 0,
                rightX = Short.MAX_VALUE,
                rightY = -1,
                leftTrigger = 255,
                rightTrigger = 0,
            ),
        )

        assertEquals(expected.toList(), actual.toList())
        assertEquals(
            GamepadState(0x15, 2, Short.MIN_VALUE, 0, Short.MAX_VALUE, -1, 255, 0),
            RrrStateCodec.decode(Device.XBOX, actual),
        )
    }

    @Test
    fun rejectsUnsortedKeyboardPayloadFromSharedInvalidVector() {
        val invalid = vector("invalid-keyboard-unsorted-usages").getString("payloadHex").decodeHex()

        assertThrows(IllegalArgumentException::class.java) {
            RrrStateCodec.decode(Device.KEYBOARD, invalid)
        }
    }

    @Test
    fun rejectsStateForWrongDeviceAndReservedBits() {
        assertThrows(IllegalArgumentException::class.java) {
            RrrStateCodec.encode(Device.XBOX, KeyboardState(0, emptyList()))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RrrStateCodec.decode(Device.MOUSE, "01e000000000000000000000000000000000".decodeHex())
        }
    }

    private fun vector(name: String): JSONObject {
        val input = requireNotNull(javaClass.classLoader?.getResourceAsStream("protocol-v1.json"))
        val vectors = JSONObject(input.bufferedReader().use { it.readText() }).getJSONArray("vectors")
        return (0 until vectors.length())
            .map { vectors.getJSONObject(it) }
            .first { it.getString("name") == name }
    }

    private fun String.decodeHex(): ByteArray {
        require(length % 2 == 0)
        return chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}
