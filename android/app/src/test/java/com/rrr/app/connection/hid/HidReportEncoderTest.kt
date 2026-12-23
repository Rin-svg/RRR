package com.rrr.app.connection.hid

import com.rrr.app.connection.Device
import com.rrr.app.connection.GamepadState
import com.rrr.app.connection.KeyboardState
import com.rrr.app.connection.MouseState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class HidReportEncoderTest {
    @Test
    fun encodesKeyboardModifiersAndSortedUsages() {
        val report = HidReportEncoder(Device.KEYBOARD)
            .encode(KeyboardState(modifiers = 2, usages = listOf(5, 4)))

        assertEquals(HidReportEncoder.KEYBOARD_REPORT_ID, report.reportId)
        assertEquals(HidReportEncoder.KEYBOARD_REPORT_SIZE, report.data.size)
        assertEquals(2.toByte(), report.data[0])
        assertEquals(0.toByte(), report.data[1])
        assertEquals(4.toByte(), report.data[2])
        assertEquals(5.toByte(), report.data[3])
        assertEquals(0.toByte(), report.data[4])
    }

    @Test
    fun convertsCumulativeMousePositionsToRelativeReports() {
        val encoder = HidReportEncoder(Device.MOUSE)
        val first = encoder.encode(MouseState(1, 100, -25, 2, -3))
        encoder.markSent(first)
        val second = encoder.encode(MouseState(0, 100, -25, 2, -3))

        assertEquals(HidReportEncoder.MOUSE_REPORT_SIZE, first.data.size)
        assertEquals(listOf(1, 100, 0, -25, -1, 2, -3), first.data.map { it.toInt() })
        assertEquals(listOf(0, 0, 0, 0, 0, 0, 0), second.data.map { it.toInt() })
    }

    @Test
    fun carriesLargeCumulativeMotionAcrossHidReportLimits() {
        val encoder = HidReportEncoder(Device.MOUSE)
        val first = encoder.encode(MouseState(0, 40_000, 0, 0, 0))
        encoder.markSent(first)
        val second = encoder.encode(MouseState(0, 40_000, 0, 0, 0))

        assertEquals(Short.MAX_VALUE.toByte(), first.data[1])
        assertEquals((Short.MAX_VALUE.toInt() ushr 8).toByte(), first.data[2])
        assertEquals((40_000 - Short.MAX_VALUE).toByte(), second.data[1])
    }

    @Test
    fun rejectsUnsupportedDeviceAndInvalidInput() {
        assertThrows(IllegalArgumentException::class.java) {
            HidReportEncoder(Device.XBOX)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HidReportEncoder(Device.KEYBOARD).encode(GamepadState(0, 0, 0, 0, 0, 0, 0, 0))
        }
    }
}
