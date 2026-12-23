package com.rrr.app.connection

data class PhoneCapabilities(
    val hidDeviceSupported: Boolean,
    val bluetoothSupported: Boolean,
    val wifiSupported: Boolean,
    val usbTetheringSupported: Boolean,
)

sealed interface CompatibilityResult {
    data object Compatible : CompatibilityResult
    data class Incompatible(val error: RrrError) : CompatibilityResult
}

fun interface CompatibilityChecker {
    fun check(
        device: Device,
        mode: ConnectionMode,
        capabilities: PhoneCapabilities,
    ): CompatibilityResult
}

class DefaultCompatibilityChecker : CompatibilityChecker {
    override fun check(
        device: Device,
        mode: ConnectionMode,
        capabilities: PhoneCapabilities,
    ): CompatibilityResult {
        if (device == Device.PS3) {
            return incompatible(RrrErrorCode.PS3_UNSUPPORTED)
        }

        return when (mode) {
            ConnectionMode.BLUETOOTH_HID -> checkBluetoothHid(device, capabilities)
            ConnectionMode.BLUETOOTH_RFCOMM ->
                if (capabilities.bluetoothSupported) {
                    CompatibilityResult.Compatible
                } else {
                    incompatible(RrrErrorCode.BLUETOOTH_UNAVAILABLE)
                }
            ConnectionMode.WIFI ->
                if (capabilities.wifiSupported) {
                    CompatibilityResult.Compatible
                } else {
                    incompatible(RrrErrorCode.WIFI_UNAVAILABLE)
                }
            ConnectionMode.USB ->
                if (capabilities.usbTetheringSupported) {
                    CompatibilityResult.Compatible
                } else {
                    incompatible(RrrErrorCode.USB_TETHERING_OFF)
                }
        }
    }

    private fun checkBluetoothHid(
        device: Device,
        capabilities: PhoneCapabilities,
    ): CompatibilityResult {
        if (device != Device.KEYBOARD && device != Device.MOUSE) {
            return incompatible(RrrErrorCode.DEVICE_MODE_UNSUPPORTED)
        }
        if (!capabilities.bluetoothSupported) {
            return incompatible(RrrErrorCode.BLUETOOTH_UNAVAILABLE)
        }
        if (!capabilities.hidDeviceSupported) {
            return incompatible(RrrErrorCode.BT_HID_UNAVAILABLE)
        }
        return CompatibilityResult.Compatible
    }

    private fun incompatible(code: RrrErrorCode) =
        CompatibilityResult.Incompatible(
            RrrError(
                code = code,
                retryable = code != RrrErrorCode.PS3_UNSUPPORTED &&
                    code != RrrErrorCode.DEVICE_MODE_UNSUPPORTED,
            ),
        )
}
