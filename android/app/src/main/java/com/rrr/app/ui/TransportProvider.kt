package com.rrr.app.ui

import android.content.Context
import com.rrr.app.compatibility.Device as UiDevice
import com.rrr.app.compatibility.Mode
import com.rrr.app.connection.Device as ConnectionDevice
import com.rrr.app.connection.PlaceholderTransport
import com.rrr.app.connection.Target
import com.rrr.app.connection.Transport
import com.rrr.app.connection.bluetooth.BluetoothRfcommConnector
import com.rrr.app.connection.protocol.BcSecureRrrSessionFactory
import com.rrr.app.connection.protocol.RrrSessionTransport
import com.rrr.app.connection.protocol.UdpDatagramChannel
import com.rrr.app.connection.security.AndroidPairingSecretStore
import com.rrr.app.connection.hid.BluetoothHidDeviceTransport

/** Conversion entre l'enum Device des écrans et celui du module connection de Rafael. */
fun UiDevice.toConnectionDevice(): ConnectionDevice = when (this) {
    UiDevice.KEYBOARD -> ConnectionDevice.KEYBOARD
    UiDevice.MOUSE -> ConnectionDevice.MOUSE
    UiDevice.XBOX -> ConnectionDevice.XBOX
    UiDevice.PS3 -> ConnectionDevice.PS3
    UiDevice.PS4 -> ConnectionDevice.PS4
    UiDevice.PS5 -> ConnectionDevice.PS5
}

/**
 * Vrai si la cible correspond à une adresse MAC Bluetooth réelle (ex: AA:BB:CC:DD:EE:FF).
 * Permet de distinguer un vrai PC Bluetooth de la cible démo IP (192.168.1.42).
 */
fun isBluetoothMacAddress(address: String): Boolean =
    MAC_REGEX.matches(address.trim())

private val MAC_REGEX = Regex("^[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}$")

/**
 * Sélectionne le transport adapté entre le module connection de Rafael et le mode démo :
 * - Clavier/Souris + Bluetooth + adresse MAC réelle -> [BluetoothHidDeviceTransport] (HID direct, sans compagnon).
 * - Cible démo -> transport de démonstration.
 * - Autres cas -> session RRR sécurisée sur UDP (Wi-Fi/USB) ou RFCOMM.
 */
object TransportProvider {
    fun create(
        context: Context,
        device: UiDevice,
        mode: Mode,
        target: Target,
        fallbackTransport: Transport,
    ): Transport {
        if (target.isDemo) {
            return fallbackTransport
        }

        val useDirectHid =
            mode == Mode.BLUETOOTH &&
                (device == UiDevice.KEYBOARD || device == UiDevice.MOUSE) &&
                isBluetoothMacAddress(target.address)

        if (useDirectHid) {
            return BluetoothHidDeviceTransport(
                context = context.applicationContext,
                deviceType = device.toConnectionDevice(),
            )
        }

        val applicationContext = context.applicationContext
        val sessionFactory = BcSecureRrrSessionFactory(
            channelProvider = { selectedTarget ->
                if (mode == Mode.BLUETOOTH) {
                    BluetoothRfcommConnector(applicationContext).connect(selectedTarget)
                } else {
                    println("RRR UDP target ${selectedTarget.address}:${UdpDatagramChannel.DEFAULT_PORT}")
                    UdpDatagramChannel(context = applicationContext).also { it.connect(selectedTarget) }
                }
            },
            pairingSecretStore = AndroidPairingSecretStore(applicationContext),
        )
        return RrrSessionTransport(
            device = device.toConnectionDevice(),
            sessionFactory = sessionFactory,
        )
    }
}
