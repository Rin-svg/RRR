package com.rrr.app.ui.screens

import com.rrr.app.compatibility.Mode
import com.rrr.app.connection.AndroidLocalNetworks
import com.rrr.app.connection.PcDiscovery
import com.rrr.app.connection.Target
import com.rrr.app.connection.bluetooth.BondedDeviceDescriptor
import com.rrr.app.connection.bluetooth.BLUETOOTH_PAIRING_HINT
import com.rrr.app.connection.bluetooth.bondedDeviceTargets
import com.rrr.app.connection.bluetooth.enrichBondedTargets
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Le mode Bluetooth doit n'utiliser que les appareils appariés au niveau système : la découverte
 * UDP/IPv4 n'est jamais appelée (sinon « aucune interface IPv4 » s'affiche avec le Wi-Fi et le
 * partage USB coupés).
 */
class BluetoothModeDiscoveryTest {
    private class RecordingDiscovery(private val result: List<Target>) : PcDiscovery {
        var calls = 0
            private set

        override suspend fun findTargets(
            preferredSubnets: List<AndroidLocalNetworks.Subnet>,
        ): List<Target> {
            calls++
            return result
        }
    }

    private val pairedPc = BondedDeviceDescriptor(
        name = "PC-RAYAN",
        address = "00:1A:7D:DA:71:13",
        isComputer = true,
    )

    @Test
    fun bluetoothModeNeverCallsTheIpv4Discovery() = runBlocking {
        val ipv4 = RecordingDiscovery(
            listOf(Target(name = "PC Wi-Fi", address = "192.168.1.42", networkAddress = "192.168.1.42")),
        )
        val bluetooth = RecordingDiscovery(bondedDeviceTargets(listOf(pairedPc)))

        val selected = discoveryForMode(Mode.BLUETOOTH, ipv4, bluetooth)
        val targets = selected.findTargets()

        assertSame(bluetooth, selected)
        assertEquals("La découverte IPv4 ne doit jamais tourner en Bluetooth", 0, ipv4.calls)
        assertEquals(1, bluetooth.calls)
        assertEquals(listOf("00:1A:7D:DA:71:13"), targets.map { it.bluetoothAddress })
    }

    @Test
    fun wifiAndUsbModesKeepUsingTheIpv4Discovery() {
        val ipv4 = RecordingDiscovery(emptyList())
        val bluetooth = RecordingDiscovery(emptyList())

        assertSame(ipv4, discoveryForMode(Mode.WIFI, ipv4, bluetooth))
        assertSame(ipv4, discoveryForMode(Mode.USB, ipv4, bluetooth))
        assertEquals(0, bluetooth.calls)
    }

    @Test
    fun aPairedComputerIsAcceptedAsBluetoothTarget() {
        val targets = bondedDeviceTargets(listOf(pairedPc))

        assertEquals(1, targets.size)
        assertEquals("00:1A:7D:DA:71:13", targets.single().address)
        assertEquals("00:1A:7D:DA:71:13", targetForMode(targets.single(), Mode.BLUETOOTH)?.address)
    }

    @Test
    fun devicesExposingTheRrrServiceArePreferred() {
        val targets = bondedDeviceTargets(
            listOf(
                BondedDeviceDescriptor(name = "Casque", address = "84:2E:14:00:11:22"),
                pairedPc,
                BondedDeviceDescriptor(
                    name = "Sans classe",
                    address = "9C:BC:C0:00:33:44",
                    exposesRrrService = true,
                ),
            ),
        )

        assertEquals(
            listOf("00:1A:7D:DA:71:13", "9C:BC:C0:00:33:44"),
            targets.map { it.address },
        )
    }

    @Test
    fun aPairedPcRemainsSelectableEvenWithoutComputerClassOrRrrUuid() {
        // Classe Bluetooth non renseignée / SDP non interrogeable : on retombe sur la liste
        // complète pour qu'un PC apparié reste sélectionnable.
        val targets = bondedDeviceTargets(
            listOf(BondedDeviceDescriptor(name = "Bureau", address = "7C:2E:BD:00:55:66")),
        )

        assertEquals(listOf("7C:2E:BD:00:55:66"), targets.map { it.address })
    }

    @Test
    fun invalidAddressesAreIgnored() {
        assertTrue(bondedDeviceTargets(listOf(BondedDeviceDescriptor(name = "PC", address = "?"))).isEmpty())
    }

    @Test
    fun rememberedPairingIdentityIsReusedOverBluetooth() {
        val saved = Target(
            name = "PC-RAYAN",
            address = "192.168.1.42",
            companionId = "companion-42",
            networkAddress = "192.168.1.42",
            bluetoothAddress = "00:1A:7D:DA:71:13",
        )
        val bonded = bondedDeviceTargets(listOf(pairedPc))

        val enriched = enrichBondedTargets(bonded, listOf(saved))

        // Même identité de compagnon qu'en Wi-Fi : l'appairage mémorisé (code à 6 chiffres)
        // est réutilisé, le handshake RRR restant identique sur RFCOMM.
        assertEquals("companion-42", enriched.single().companionId)
        assertEquals("00:1A:7D:DA:71:13", targetForMode(enriched.single(), Mode.BLUETOOTH)?.address)
    }

    @Test
    fun pairingHintTellsTheUserToEnableBluetoothAndPairThePc() {
        assertTrue(BLUETOOTH_PAIRING_HINT.contains("Activez le Bluetooth"))
        assertTrue(BLUETOOTH_PAIRING_HINT.contains("appariez ce PC"))
    }
}
