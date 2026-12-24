package com.rrr.app.ui

import android.content.Context
import com.rrr.app.compatibility.Device as UiDevice
import com.rrr.app.compatibility.Mode
import com.rrr.app.connection.Device as ConnectionDevice
import com.rrr.app.connection.PlaceholderTransport
import com.rrr.app.connection.Target
import com.rrr.app.connection.Transport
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
 * - Autres cas (Wi-Fi/USB/RFCOMM ou cible démo) -> [PlaceholderTransport] tant que la
 *   [com.rrr.app.connection.protocol.SecureRrrSessionFactory] J-PAKE n'est pas branchée.
 */
object TransportProvider {
    fun create(
        context: Context,
        device: UiDevice,
        mode: Mode,
        target: Target,
        fallbackTransport: Transport,
    ): Transport {
        val useDirectHid =
            mode == Mode.BLUETOOTH &&
                (device == UiDevice.KEYBOARD || device == UiDevice.MOUSE) &&
                isBluetoothMacAddress(target.address)

        return if (useDirectHid) {
            BluetoothHidDeviceTransport(
                context = context.applicationContext,
                deviceType = device.toConnectionDevice(),
            )
        } else {
            fallbackTransport
        }
    }
}
