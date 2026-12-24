package com.rrr.app.ui

import com.rrr.app.compatibility.Device
import com.rrr.app.compatibility.Mode
import com.rrr.app.connection.Target

sealed interface Route {
    data object DeviceSelect : Route
    data class ModeSelect(val device: Device) : Route
    data class TargetSelect(val device: Device, val mode: Mode) : Route
    data class Connecting(val device: Device, val mode: Mode, val target: Target) : Route
    data class Control(val device: Device, val mode: Mode, val target: Target) : Route
}
