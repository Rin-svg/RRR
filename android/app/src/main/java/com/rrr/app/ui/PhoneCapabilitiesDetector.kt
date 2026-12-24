package com.rrr.app.ui

import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.rrr.app.compatibility.PhoneCapabilities

/** Détecte les capacités du téléphone au lancement (repli Wi-Fi ou USB si HID direct absent). */
object PhoneCapabilitiesDetector {

    @Suppress("DEPRECATION")
    fun detect(context: Context): PhoneCapabilities {
        val hasBluetooth = context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH)
        // Le profil HID Device n'est exposé publiquement qu'à partir d'Android 13.
        val hidDevice = hasBluetooth && Build.VERSION.SDK_INT >= 33 && BluetoothAdapter.getDefaultAdapter() != null
        return PhoneCapabilities(bluetoothHidDevice = hidDevice)
    }
}
