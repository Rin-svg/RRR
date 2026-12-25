package com.rrr.app.connection.protocol

import com.rrr.app.connection.Device
import com.rrr.app.connection.GamepadState
import com.rrr.app.connection.InputState
import com.rrr.app.connection.KeyboardState
import com.rrr.app.connection.MouseState
import java.nio.ByteBuffer
import java.nio.ByteOrder

object RrrStateCodec {
    private const val SCHEMA_VERSION = 1

    fun encode(device: Device, state: InputState): ByteArray {
        return when {
            device == Device.DESKTOP && state is KeyboardState ->
                encodeDesktopState(DESKTOP_KEYBOARD, encodeKeyboard(state))
            device == Device.DESKTOP && state is MouseState ->
                encodeDesktopState(DESKTOP_MOUSE, encodeMouse(state))
            device == Device.KEYBOARD && state is KeyboardState -> encodeKeyboard(state)
            device == Device.MOUSE && state is MouseState -> encodeMouse(state)
            device in GAMEPAD_DEVICES && state is GamepadState -> encodeGamepad(state)
            else -> throw IllegalArgumentException("Input state does not match the selected device")
        }
    }

    fun decode(device: Device, payload: ByteArray): InputState {
        require(payload.isNotEmpty()) { "STATE payload is empty" }
        val buffer = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN)
        require((buffer.get().toInt() and 0xff) == SCHEMA_VERSION) {
            "Unsupported STATE schema"
        }

        return when (device) {
            Device.DESKTOP -> decodeDesktop(buffer)
            Device.KEYBOARD -> decodeKeyboard(buffer)
            Device.MOUSE -> decodeMouse(buffer)
            Device.XBOX, Device.PS4, Device.PS5 -> decodeGamepad(buffer)
            Device.PS3 -> throw IllegalArgumentException("PS3 STATE is not supported")
        }.also {
            require(!buffer.hasRemaining()) { "Trailing bytes in STATE payload" }
        }
    }

    private fun encodeDesktopState(inputType: Byte, payload: ByteArray): ByteArray =
        byteArrayOf(SCHEMA_VERSION.toByte(), inputType) + payload.copyOfRange(1, payload.size)

    private fun decodeDesktop(buffer: ByteBuffer): InputState {
        require(buffer.hasRemaining()) { "Desktop STATE is missing its input type" }
        return when (buffer.get()) {
            DESKTOP_KEYBOARD -> decodeKeyboard(buffer)
            DESKTOP_MOUSE -> decodeMouse(buffer)
            else -> throw IllegalArgumentException("Unsupported desktop input type")
        }
    }

    private fun encodeKeyboard(state: KeyboardState): ByteArray {
        require(state.modifiers in 0..0xff) { "Keyboard modifiers must fit in one byte" }
        require(state.usages.size <= 32) { "Keyboard STATE supports at most 32 usages" }
        val usages = state.usages.sorted()
        require(usages.all { it in 0x04..0xdf }) { "Invalid HID keyboard usage" }
        require(usages.distinct().size == usages.size) { "Duplicate HID keyboard usage" }

        return ByteBuffer.allocate(3 + usages.size)
            .order(ByteOrder.BIG_ENDIAN)
            .put(SCHEMA_VERSION.toByte())
            .put(state.modifiers.toByte())
            .put(usages.size.toByte())
            .apply { usages.forEach { put(it.toByte()) } }
            .array()
    }

    private fun decodeKeyboard(buffer: ByteBuffer): KeyboardState {
        require(buffer.remaining() >= 2) { "Truncated keyboard STATE" }
        val modifiers = buffer.get().toInt() and 0xff
        val count = buffer.get().toInt() and 0xff
        require(count <= 32 && buffer.remaining() == count) { "Invalid keyboard usage count" }
        val usages = List(count) { buffer.get().toInt() and 0xff }
        require(usages.all { it in 0x04..0xdf }) { "Invalid HID keyboard usage" }
        require(usages.zipWithNext().all { (left, right) -> left < right }) {
            "Keyboard usages must be strictly increasing"
        }
        return KeyboardState(modifiers, usages)
    }

    private fun encodeMouse(state: MouseState): ByteArray {
        require(state.buttons in 0..0x1f) { "Reserved mouse button bits must be zero" }
        return ByteBuffer.allocate(18)
            .order(ByteOrder.BIG_ENDIAN)
            .put(SCHEMA_VERSION.toByte())
            .put(state.buttons.toByte())
            .putInt(state.x)
            .putInt(state.y)
            .putInt(state.wheelVertical)
            .putInt(state.wheelHorizontal)
            .array()
    }

    private fun decodeMouse(buffer: ByteBuffer): MouseState {
        require(buffer.remaining() == 17) { "Invalid mouse STATE length" }
        val buttons = buffer.get().toInt() and 0xff
        require((buttons and 0xe0) == 0) { "Reserved mouse button bits must be zero" }
        return MouseState(
            buttons = buttons,
            x = buffer.int,
            y = buffer.int,
            wheelVertical = buffer.int,
            wheelHorizontal = buffer.int,
        )
    }

    private fun encodeGamepad(state: GamepadState): ByteArray {
        require(state.buttons in 0..0x07ff) { "Reserved gamepad button bits must be zero" }
        require(state.dpad in 0..8) { "Invalid d-pad value" }
        require(state.leftTrigger in 0..0xff && state.rightTrigger in 0..0xff) {
            "Gamepad triggers must fit in one byte"
        }
        return ByteBuffer.allocate(14)
            .order(ByteOrder.BIG_ENDIAN)
            .put(SCHEMA_VERSION.toByte())
            .putShort(state.buttons.toShort())
            .put(state.dpad.toByte())
            .putShort(state.leftX)
            .putShort(state.leftY)
            .putShort(state.rightX)
            .putShort(state.rightY)
            .put(state.leftTrigger.toByte())
            .put(state.rightTrigger.toByte())
            .array()
    }

    private fun decodeGamepad(buffer: ByteBuffer): GamepadState {
        require(buffer.remaining() == 13) { "Invalid gamepad STATE length" }
        val buttons = buffer.short.toInt() and 0xffff
        val dpad = buffer.get().toInt() and 0xff
        require((buttons and 0xf800) == 0) { "Reserved gamepad button bits must be zero" }
        require(dpad in 0..8) { "Invalid d-pad value" }
        return GamepadState(
            buttons = buttons,
            dpad = dpad,
            leftX = buffer.short,
            leftY = buffer.short,
            rightX = buffer.short,
            rightY = buffer.short,
            leftTrigger = buffer.get().toInt() and 0xff,
            rightTrigger = buffer.get().toInt() and 0xff,
        )
    }

    private val GAMEPAD_DEVICES = setOf(Device.XBOX, Device.PS4, Device.PS5)
    private const val DESKTOP_KEYBOARD: Byte = 0x01
    private const val DESKTOP_MOUSE: Byte = 0x02
}
