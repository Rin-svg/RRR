package com.rrr.app.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompatibilityContractTest {
    private val checker = DefaultCompatibilityChecker()
    private val fullCapabilities = PhoneCapabilities(
        hidDeviceSupported = true,
        bluetoothSupported = true,
        wifiSupported = true,
        usbTetheringSupported = true,
    )

    @Test
    fun ps3IsRejectedForEveryMode() {
        ConnectionMode.entries.forEach { mode ->
            val result = checker.check(Device.PS3, mode, fullCapabilities)

            assertEquals(
                RrrErrorCode.PS3_UNSUPPORTED,
                (result as CompatibilityResult.Incompatible).error.code,
            )
        }
    }

    @Test
    fun hidDirectSupportsKeyboardAndMouseOnly() {
        assertTrue(
            checker.check(
                Device.KEYBOARD,
                ConnectionMode.BLUETOOTH_HID,
                fullCapabilities,
            ) is CompatibilityResult.Compatible,
        )
        assertEquals(
            RrrErrorCode.DEVICE_MODE_UNSUPPORTED,
            (checker.check(
                Device.XBOX,
                ConnectionMode.BLUETOOTH_HID,
                fullCapabilities,
            ) as CompatibilityResult.Incompatible).error.code,
        )
    }

    @Test
    fun hidDirectRequiresPhoneCapability() {
        val noHid = fullCapabilities.copy(hidDeviceSupported = false)

        assertEquals(
            RrrErrorCode.BT_HID_UNAVAILABLE,
            (checker.check(
                Device.MOUSE,
                ConnectionMode.BLUETOOTH_HID,
                noHid,
            ) as CompatibilityResult.Incompatible).error.code,
        )
    }

    @Test
    fun hidDirectRequiresBluetooth() {
        val noBluetooth = fullCapabilities.copy(bluetoothSupported = false)

        assertEquals(
            RrrErrorCode.BLUETOOTH_UNAVAILABLE,
            (checker.check(
                Device.MOUSE,
                ConnectionMode.BLUETOOTH_HID,
                noBluetooth,
            ) as CompatibilityResult.Incompatible).error.code,
        )
    }

    @Test
    fun usbRequiresTethering() {
        val noTethering = fullCapabilities.copy(usbTetheringSupported = false)

        assertEquals(
            RrrErrorCode.USB_TETHERING_OFF,
            (checker.check(Device.KEYBOARD, ConnectionMode.USB, noTethering)
                as CompatibilityResult.Incompatible).error.code,
        )
    }

    @Test
    fun bluetoothRfcommRequiresBluetooth() {
        val noBluetooth = fullCapabilities.copy(bluetoothSupported = false)

        assertEquals(
            RrrErrorCode.BLUETOOTH_UNAVAILABLE,
            (checker.check(Device.XBOX, ConnectionMode.BLUETOOTH_RFCOMM, noBluetooth)
                as CompatibilityResult.Incompatible).error.code,
        )
    }

    @Test
    fun wifiModeRequiresWifi() {
        val noWifi = fullCapabilities.copy(wifiSupported = false)

        assertEquals(
            RrrErrorCode.WIFI_UNAVAILABLE,
            (checker.check(Device.KEYBOARD, ConnectionMode.WIFI, noWifi)
                as CompatibilityResult.Incompatible).error.code,
        )
    }
}
