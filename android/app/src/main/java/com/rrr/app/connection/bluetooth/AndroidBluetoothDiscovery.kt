package com.rrr.app.connection.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.rrr.app.connection.AndroidLocalNetworks
import com.rrr.app.connection.PcDiscovery
import com.rrr.app.connection.Target
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Découverte de cible dédiée au mode Bluetooth.
 *
 * Elle n'appelle jamais la découverte UDP/IPv4 et n'exige aucune interface locale : la seule
 * source est la liste des appareils appariés au niveau système (BluetoothAdapter.bondedDevices).
 * [preferredSubnets] est donc explicitement ignoré.
 */
class AndroidBluetoothDiscovery(
    private val appContext: Context,
) : PcDiscovery {

    override suspend fun findTargets(
        preferredSubnets: List<AndroidLocalNetworks.Subnet>,
    ): List<Target> = withContext(Dispatchers.IO) {
        requireBluetoothConnectPermission()
        val adapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter
            ?: throw IOException("Bluetooth indisponible sur ce téléphone.")
        if (!adapter.isEnabled) {
            throw IOException(BLUETOOTH_PAIRING_HINT)
        }
        bondedDeviceTargets(adapter.bondedDevices.orEmpty().map(::describe))
    }

    @SuppressLint("MissingPermission")
    private fun describe(device: BluetoothDevice): BondedDeviceDescriptor {
        // getUuids()/getName() exigent BLUETOOTH_CONNECT (vérifié ci-dessus) et peuvent être
        // null tant que la SDP du PC n'a pas été interrogée : d'où le repli conservateur.
        val exposesRrrService = device.uuids
            ?.any { it.uuid == RrrRfcomm.SERVICE_UUID } == true
        return BondedDeviceDescriptor(
            name = device.name ?: device.alias ?: "",
            address = device.address,
            exposesRrrService = exposesRrrService,
            isComputer = device.bluetoothClass?.majorDeviceClass ==
                BluetoothClass.Device.Major.COMPUTER,
        )
    }

    private fun requireBluetoothConnectPermission() {
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException("BLUETOOTH_CONNECT permission has not been granted")
        }
    }
}
