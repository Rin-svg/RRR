package com.rrr.app.ui

import android.content.Context
import com.rrr.app.compatibility.Device as UiDevice
import com.rrr.app.compatibility.Mode
import com.rrr.app.connection.Device as ConnectionDevice
import com.rrr.app.connection.PlaceholderTransport
import com.rrr.app.connection.Target
import com.rrr.app.connection.Transport
import com.rrr.app.connection.bluetooth.BluetoothRfcommConnector
import com.rrr.app.connection.bluetooth.sessionPolicyForMode
import com.rrr.app.connection.bluetooth.sessionTimeoutForMode
import com.rrr.app.connection.protocol.BcSecureRrrSessionFactory
import com.rrr.app.connection.protocol.RrrSessionTransport
import com.rrr.app.connection.protocol.UdpDatagramChannel
import com.rrr.app.connection.security.AndroidPairingSecretStore

/** Conversion entre l'enum Device des écrans et celui du module connection de Rafael. */
fun UiDevice.toConnectionDevice(): ConnectionDevice = when (this) {
    UiDevice.KEYBOARD -> ConnectionDevice.KEYBOARD
    UiDevice.MOUSE -> ConnectionDevice.MOUSE
    UiDevice.XBOX -> ConnectionDevice.XBOX
    // La manette arcade est toujours exposée comme une manette Xbox ou une DualShock 4.
    UiDevice.ARCADE -> ConnectionDevice.XBOX
    UiDevice.PS4 -> ConnectionDevice.PS4
    UiDevice.PS5 -> ConnectionDevice.PS5
}

/**
 * Sélectionne le transport adapté entre le module connection de Rafael et le mode démo :
 * - Cible démo -> transport de démonstration.
 * - Toutes les connexions réelles -> session RRR sécurisée sur UDP (Wi-Fi/USB) ou RFCOMM.
 */
object TransportProvider {
    fun create(
        context: Context,
        device: UiDevice,
        mode: Mode,
        target: Target,
        fallbackTransport: Transport,
        arcadeProfile: ArcadeProfile = ArcadeProfile.XBOX,
        playstationPcMode: PlayStationPcMode = PlayStationPcMode.PLAYSTATION,
    ): Transport {
        if (target.isDemo) {
            return fallbackTransport
        }

        val applicationContext = context.applicationContext
        // Bluetooth : HELLO et OPEN attendent au moins 8 s (VIIPER + usbip-win2 prennent
        // 300 à 600 ms, parfois plus au premier montage HID, pour exposer la manette).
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
            finalReplyTimeoutMillis = sessionTimeoutForMode(mode),
        )
        return RrrSessionTransport(
            device = when (device) {
                UiDevice.KEYBOARD, UiDevice.MOUSE -> ConnectionDevice.DESKTOP
                UiDevice.ARCADE -> arcadeProfile.toConnectionDevice()
                UiDevice.PS4, UiDevice.PS5 -> playstationPcMode.toConnectionDevice(device)
                else -> device.toConnectionDevice()
            },
            sessionFactory = sessionFactory,
            policy = sessionPolicyForMode(mode),
        )
    }
}
