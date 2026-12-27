package com.rrr.app.connection

import java.net.Inet4Address
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class AndroidPcDiscoveryTest {
    private val usbSubnet = AndroidLocalNetworks.Subnet(inet4("192.168.42.1"), 24)

    @Test
    fun usbInterfaceNamesIncludeNcmUsedByPixelTethering() {
        listOf("rndis0", "usb0", "ncm0", "ncm1", "rndis1").forEach { name ->
            assertEquals(name, true, AndroidLocalNetworks.isUsbInterfaceName(name))
        }
        listOf("wlan0", "rmnet16", "ap_br_wlan2", "eth0").forEach { name ->
            assertEquals(name, false, AndroidLocalNetworks.isUsbInterfaceName(name))
        }
    }

    @Test
    fun usbAddressReplacesTheStaleWifiAddress() {
        val wifi = target("192.168.174.12")
        val usb = target("192.168.42.137")

        val merged = pickPreferredTarget(wifi, usb, listOf(usbSubnet))!!

        assertEquals("192.168.42.137", merged.address)
    }

    @Test
    fun firstResponseIsKeptWhenBothAddressesAreOutsideTheUsbSubnet() {
        val first = target("192.168.174.12")
        val second = target("10.0.0.5")

        assertSame(first, pickPreferredTarget(first, second, listOf(usbSubnet)))
    }

    @Test
    fun usbAddressIsNotReplacedByAStaleWifiAddress() {
        val usb = target("192.168.42.137")
        val wifi = target("192.168.174.12")

        assertSame(usb, pickPreferredTarget(usb, wifi, listOf(usbSubnet)))
    }

    @Test
    fun withoutPreferredSubnetsTheFirstResponseWins() {
        val first = target("192.168.174.12")
        val second = target("192.168.42.137")

        assertSame(first, pickPreferredTarget(first, second, emptyList()))
    }

    @Test
    fun firstResponseIsAcceptedWhenNothingIsMergedYet() {
        val usb = target("192.168.42.137")

        assertSame(usb, pickPreferredTarget(null, usb, listOf(usbSubnet)))
    }

    @Test
    fun mergeKeepsOneEntryPerCompanionId() {
        val found = LinkedHashMap<String, Target>()
        mergeDiscoveredTarget(found, target("192.168.174.12", companionId = "pc-1"), listOf(usbSubnet))
        mergeDiscoveredTarget(found, target("192.168.42.137", companionId = "pc-1"), listOf(usbSubnet))

        assertEquals(1, found.size)
        assertEquals("192.168.42.137", found.getValue("pc-1").address)
    }

    private fun target(address: String, companionId: String = "pc-1") = Target(
        name = "PC",
        address = address,
        companionId = companionId,
        networkAddress = address,
    )

    private fun inet4(address: String): Inet4Address = InetAddress.getByName(address) as Inet4Address
}
