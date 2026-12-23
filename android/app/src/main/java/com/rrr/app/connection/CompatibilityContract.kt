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
