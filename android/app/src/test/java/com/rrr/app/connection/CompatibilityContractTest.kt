package com.rrr.app.connection

import org.junit.Assert.assertEquals
import org.junit.Test

class CompatibilityContractTest {
    private val checker = CompatibilityChecker { device, mode, capabilities ->
        when {
            device == Device.PS3 -> CompatibilityResult.Incompatible(
                RrrError(RrrErrorCode.PS3_UNSUPPORTED, retryable = false),
            )
            mode == ConnectionMode.BLUETOOTH_HID && !capabilities.hidDeviceSupported ->
                CompatibilityResult.Incompatible(
                    RrrError(RrrErrorCode.BT_HID_UNAVAILABLE, retryable = true),
                )
            else -> CompatibilityResult.Compatible
        }
    }

    @Test
    fun ps3IsRejected() {
        val result = checker.check(
            Device.PS3,
            ConnectionMode.WIFI,
            PhoneCapabilities(true, true, true, true),
        )

        assertEquals(
            RrrErrorCode.PS3_UNSUPPORTED,
            (result as CompatibilityResult.Incompatible).error.code,
        )
    }

    @Test
    fun bluetoothHidRequiresDeviceSupport() {
        val result = checker.check(
            Device.KEYBOARD,
            ConnectionMode.BLUETOOTH_HID,
            PhoneCapabilities(false, true, true, true),
        )

        assertEquals(
            RrrErrorCode.BT_HID_UNAVAILABLE,
            (result as CompatibilityResult.Incompatible).error.code,
        )
    }
}
