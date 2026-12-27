package com.rrr.app.connection.protocol

import com.rrr.app.connection.Device
import com.rrr.app.connection.GamepadState
import com.rrr.app.connection.InputState
import com.rrr.app.connection.KeyboardState
import com.rrr.app.connection.MouseState
import com.rrr.app.connection.UnicodeTextState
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
            device == Device.DESKTOP && state is UnicodeTextState ->
                encodeDesktopState(DESKTOP_UNICODE, encodeUnicode(state))
            device == Device.KEYBOARD && state is KeyboardState -> encodeKeyboard(state)
            device == Device.KEYBOARD && state is UnicodeTextState ->
                encodeDesktopState(DESKTOP_UNICODE, encodeUnicode(state))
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
            Device.XBOX, Device.PS4, Device.PS5, Device.ARCADE_XBOX, Device.ARCADE_PS4 -> decodeGamepad(buffer)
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
            DESKTOP_UNICODE -> decodeUnicode(buffer)
            else -> throw IllegalArgumentException("Unsupported desktop input type")
        }
    }

    private fun encodeUnicode(state: UnicodeTextState): ByteArray {
        val bytes = state.text.toByteArray(Charsets.UTF_8)
        require(bytes.isNotEmpty() && bytes.size <= MAX_UNICODE_BYTES) {
            "Unicode text must encode to 1..$MAX_UNICODE_BYTES UTF-8 bytes"
        }
        return ByteBuffer.allocate(2 + bytes.size)
            .order(ByteOrder.BIG_ENDIAN)
            .put(SCHEMA_VERSION.toByte())
            .put(bytes.size.toByte())
            .put(bytes)
            .array()
    }

    private fun decodeUnicode(buffer: ByteBuffer): UnicodeTextState {
        require(buffer.hasRemaining()) { "Truncated unicode STATE" }
        val byteCount = buffer.get().toInt() and 0xff
        require(byteCount in 1..MAX_UNICODE_BYTES && buffer.remaining() == byteCount) {
            "Invalid unicode STATE length"
        }
        val bytes = ByteArray(byteCount)
        buffer.get(bytes)
        return UnicodeTextState(bytes.toString(Charsets.UTF_8))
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

    /**
     * Sérialise un [GamepadState] directement dans [target] (14 octets minimum)
     * sans allocation mémoire par paquet pour le chemin temps réel 120 Hz.
     */
    fun encodeGamepadInto(state: GamepadState, target: ByteArray): Int {
        require(target.size >= GAMEPAD_PAYLOAD_SIZE) {
            "Gamepad target buffer must hold at least $GAMEPAD_PAYLOAD_SIZE bytes"
        }
        require(state.buttons in 0..GAMEPAD_BUTTONS_MASK) {
            "Reserved gamepad button bits must be zero"
        }
        require(state.dpad in 0..8) { "Invalid d-pad value" }
        require(state.leftTrigger in 0..0xff && state.rightTrigger in 0..0xff) {
            "Gamepad triggers must fit in one byte"
        }
        target[0] = SCHEMA_VERSION.toByte()
        target[1] = (state.buttons shr 8).toByte()
        target[2] = state.buttons.toByte()
        target[3] = state.dpad.toByte()
        val lx = state.leftX.toInt()
        val ly = state.leftY.toInt()
        val rx = state.rightX.toInt()
        val ry = state.rightY.toInt()
        target[4] = (lx shr 8).toByte()
        target[5] = lx.toByte()
        target[6] = (ly shr 8).toByte()
        target[7] = ly.toByte()
        target[8] = (rx shr 8).toByte()
        target[9] = rx.toByte()
        target[10] = (ry shr 8).toByte()
        target[11] = ry.toByte()
        target[12] = state.leftTrigger.toByte()
        target[13] = state.rightTrigger.toByte()
        return GAMEPAD_PAYLOAD_SIZE
    }

    private fun encodeGamepad(state: GamepadState): ByteArray {
        val out = ByteArray(GAMEPAD_PAYLOAD_SIZE)
        encodeGamepadInto(state, out)
        return out
    }

    private fun decodeGamepad(buffer: ByteBuffer): GamepadState {
        require(buffer.remaining() == 13) { "Invalid gamepad STATE length" }
        val buttons = buffer.short.toInt() and 0xffff
        val dpad = buffer.get().toInt() and 0xff
        require((buttons and GAMEPAD_RESERVED_MASK) == 0) {
            "Reserved gamepad button bits must be zero"
        }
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

    private val GAMEPAD_DEVICES = setOf(
        Device.XBOX, Device.PS4, Device.PS5, Device.ARCADE_XBOX, Device.ARCADE_PS4,
    )
    private const val DESKTOP_KEYBOARD: Byte = 0x01
    private const val DESKTOP_MOUSE: Byte = 0x02
    private const val DESKTOP_UNICODE: Byte = 0x03
    private const val MAX_UNICODE_BYTES = 64
    private const val GAMEPAD_BUTTONS_MASK = 0x3fff
    private const val GAMEPAD_RESERVED_MASK = 0xc000
    const val GAMEPAD_PAYLOAD_SIZE = 14
}
