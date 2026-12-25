package com.rrr.app.ui.screens

import com.rrr.app.compatibility.Mode
import com.rrr.app.connection.Target
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TargetEndpointTest {
    @Test
    fun usesTheModeSpecificDiscoveredEndpoint() {
        val target = Target(
            name = "PC",
            address = "192.168.1.20",
            networkAddress = "192.168.1.20",
            bluetoothAddress = "00:1A:7D:DA:71:13",
        )

        assertEquals("192.168.1.20", targetForMode(target, Mode.WIFI)?.address)
        assertEquals("00:1A:7D:DA:71:13", targetForMode(target, Mode.BLUETOOTH)?.address)
    }

    @Test
    fun manualAddressesAreAcceptedOnlyForTheirTransport() {
        val networkTarget = Target(name = "PC", address = "192.168.1.20")
        val bluetoothTarget = Target(name = "PC", address = "00:1A:7D:DA:71:13")

        assertEquals("192.168.1.20", targetForMode(networkTarget, Mode.USB)?.address)
        assertNull(targetForMode(networkTarget, Mode.BLUETOOTH))
        assertEquals("00:1A:7D:DA:71:13", targetForMode(bluetoothTarget, Mode.BLUETOOTH)?.address)
        assertNull(targetForMode(bluetoothTarget, Mode.WIFI))
    }
}
