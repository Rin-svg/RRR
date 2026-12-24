package com.rrr.app.compatibility

/**
 * Capacités du téléphone utiles à la matrice de compatibilité.
 *
 * @property bluetoothHidDevice le téléphone prend en charge le profil Bluetooth HID Device
 * (clavier et souris Bluetooth directs, sans compagnon).
 */
data class PhoneCapabilities(
    val bluetoothHidDevice: Boolean,
)
