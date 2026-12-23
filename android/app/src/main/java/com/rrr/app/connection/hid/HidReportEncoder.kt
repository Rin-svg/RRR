package com.rrr.app.connection.hid

import com.rrr.app.connection.Device
import com.rrr.app.connection.GamepadState
import com.rrr.app.connection.InputState
import com.rrr.app.connection.KeyboardState
import com.rrr.app.connection.MouseState
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class HidReport(
    val reportId: Int,
    val data: ByteArray,
    internal val mousePosition: MouseCumulativePosition? = null,
)

data class MouseCumulativePosition(
    val x: Int,
    val y: Int,
    val wheelVertical: Int,
    val wheelHorizontal: Int,
)

class HidReportEncoder(private val device: Device) {
    private var sentMouseX = 0
    private var sentMouseY = 0
    private var sentWheelVertical = 0
    private var sentWheelHorizontal = 0

    init {
        require(device == Device.KEYBOARD || device == Device.MOUSE) {
            "Bluetooth HID direct supports keyboard and mouse only"
        }
    }

    fun encode(state: InputState): HidReport = when {
        device == Device.KEYBOARD && state is KeyboardState -> encodeKeyboard(state)
        device == Device.MOUSE && state is MouseState -> encodeMouse(state)
        state is GamepadState -> throw IllegalArgumentException(
            "Bluetooth HID direct does not support gamepad reports",
        )
        else -> throw IllegalArgumentException("Input state does not match the selected device")
    }

    fun releaseAll(): HidReport = when (device) {
        Device.KEYBOARD -> encodeKeyboard(KeyboardState(modifiers = 0, usages = emptyList()))
        Device.MOUSE -> encodeMouse(
            MouseState(
                buttons = 0,
                x = sentMouseX,
                y = sentMouseY,
                wheelVertical = sentWheelVertical,
                wheelHorizontal = sentWheelHorizontal,
            ),
        )
        else -> throw IllegalStateException("Unsupported Bluetooth HID device")
    }

    fun markSent(report: HidReport) {
        report.mousePosition?.let { position ->
            sentMouseX = position.x
            sentMouseY = position.y
            sentWheelVertical = position.wheelVertical
            sentWheelHorizontal = position.wheelHorizontal
        }
    }

    fun reset() {
        sentMouseX = 0
        sentMouseY = 0
        sentWheelVertical = 0
        sentWheelHorizontal = 0
    }

    private fun encodeKeyboard(state: KeyboardState): HidReport {
        require(state.modifiers in 0..0xff) { "Keyboard modifiers must fit in one byte" }
        require(state.usages.size <= KEYBOARD_USAGE_COUNT) {
            "Keyboard HID report supports at most $KEYBOARD_USAGE_COUNT usages"
        }
        val usages = state.usages.sorted()
        require(usages.all { it in 0x04..0xdf }) { "Invalid HID keyboard usage" }
        require(usages.distinct().size == usages.size) { "Duplicate HID keyboard usage" }

        val data = ByteArray(KEYBOARD_REPORT_SIZE)
        data[0] = state.modifiers.toByte()
        usages.forEachIndexed { index, usage -> data[index + 2] = usage.toByte() }
        return HidReport(KEYBOARD_REPORT_ID, data)
    }

    private fun encodeMouse(state: MouseState): HidReport {
        require(state.buttons in 0..0x1f) { "Reserved mouse button bits must be zero" }
        val x = relativeDelta(state.x, sentMouseX, AXIS_MIN.toInt(), AXIS_MAX.toInt())
        val y = relativeDelta(state.y, sentMouseY, AXIS_MIN.toInt(), AXIS_MAX.toInt())
        val wheelVertical = relativeDelta(
            state.wheelVertical,
            sentWheelVertical,
            WHEEL_MIN,
            WHEEL_MAX,
        )
        val wheelHorizontal = relativeDelta(
            state.wheelHorizontal,
            sentWheelHorizontal,
            WHEEL_MIN,
            WHEEL_MAX,
        )

        val data = ByteBuffer.allocate(MOUSE_REPORT_SIZE)
            .order(ByteOrder.LITTLE_ENDIAN)
            .put(state.buttons.toByte())
            .putShort(x.toShort())
            .putShort(y.toShort())
            .put(wheelVertical.toByte())
            .put(wheelHorizontal.toByte())
            .array()

        return HidReport(
            reportId = MOUSE_REPORT_ID,
            data = data,
            mousePosition = MouseCumulativePosition(
                x = advanceCumulative(sentMouseX, x),
                y = advanceCumulative(sentMouseY, y),
                wheelVertical = advanceCumulative(sentWheelVertical, wheelVertical),
                wheelHorizontal = advanceCumulative(sentWheelHorizontal, wheelHorizontal),
            ),
        )
    }

    private fun relativeDelta(
        target: Int,
        sent: Int,
        minimum: Int,
        maximum: Int,
    ): Int = (target.toLong() - sent.toLong()).coerceIn(minimum.toLong(), maximum.toLong()).toInt()

    private fun advanceCumulative(sent: Int, delta: Int): Int =
        (sent.toLong() + delta).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()

    companion object {
        const val KEYBOARD_REPORT_ID = 1
        const val MOUSE_REPORT_ID = 2
        const val KEYBOARD_REPORT_SIZE = 34
        const val MOUSE_REPORT_SIZE = 7
        const val KEYBOARD_USAGE_COUNT = 32

        private const val AXIS_MIN = Short.MIN_VALUE
        private const val AXIS_MAX = Short.MAX_VALUE
        private const val WHEEL_MIN = -127
        private const val WHEEL_MAX = 127

        val KEYBOARD_REPORT_DESCRIPTOR = byteArrayOf(
            0x05, 0x01, 0x09, 0x06, 0xa1.toByte(), 0x01, 0x85.toByte(), KEYBOARD_REPORT_ID.toByte(),
            0x05, 0x07, 0x19, 0xe0.toByte(), 0x29, 0xe7.toByte(), 0x15, 0x00, 0x25, 0x01,
            0x75, 0x01, 0x95.toByte(), 0x08, 0x81.toByte(), 0x02,
            0x95.toByte(), 0x01, 0x75, 0x03, 0x81.toByte(), 0x03,
            0x05, 0x07, 0x19, 0x04, 0x29, 0xdf.toByte(), 0x15, 0x00, 0x26, 0xdf.toByte(),
            0x00, 0x75, 0x08.toByte(), 0x95.toByte(), KEYBOARD_USAGE_COUNT.toByte(), 0x81.toByte(),
            0x00, 0xc0.toByte(),
        )

        val MOUSE_REPORT_DESCRIPTOR = byteArrayOf(
            0x05, 0x01, 0x09, 0x02, 0xa1.toByte(), 0x01, 0x85.toByte(), MOUSE_REPORT_ID.toByte(),
            0x09, 0x01, 0xa1.toByte(), 0x00,
            0x05, 0x09, 0x19, 0x01, 0x29, 0x05, 0x15, 0x00, 0x25, 0x01,
            0x95.toByte(), 0x05, 0x75, 0x01, 0x81.toByte(), 0x02,
            0x95.toByte(), 0x01, 0x75, 0x03, 0x81.toByte(), 0x03,
            0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x16, 0x00, 0x80.toByte(),
            0x26, 0xff.toByte(), 0x7f, 0x75, 0x10, 0x95.toByte(), 0x02, 0x81.toByte(), 0x06,
            0x09, 0x38, 0x15, 0x81.toByte(), 0x25, 0x7f, 0x75, 0x08.toByte(),
            0x95.toByte(), 0x01, 0x81.toByte(), 0x06,
            0x05, 0x0c, 0x0a, 0x38, 0x02, 0x15, 0x81.toByte(), 0x25, 0x7f,
            0x75, 0x08.toByte(), 0x95.toByte(), 0x01, 0x81.toByte(), 0x06,
            0xc0.toByte(), 0xc0.toByte(),
        )
    }
}
