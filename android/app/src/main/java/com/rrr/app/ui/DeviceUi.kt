package com.rrr.app.ui

import com.rrr.app.compatibility.Device
import com.rrr.app.compatibility.Mode

fun Device.displayName(): String = when (this) {
    Device.KEYBOARD -> "Clavier"
    Device.MOUSE -> "Souris"
    Device.XBOX -> "Manette Xbox"
    Device.ARCADE -> "Manette arcade"
    Device.PS4 -> "Manette PS4"
    Device.PS5 -> "Manette PS5"
}

fun Device.description(): String = when (this) {
    Device.KEYBOARD -> "Écrire sur le PC"
    Device.MOUSE -> "Piloter le curseur"
    Device.XBOX -> "Xbox 360, One, Series"
    Device.ARCADE -> "Levier 8 directions"
    Device.PS4 -> "DualShock 4"
    Device.PS5 -> "DualSense"
}

fun Mode.displayName(): String = when (this) {
    Mode.BLUETOOTH -> "Bluetooth"
    Mode.WIFI -> "Wi-Fi (UDP)"
    Mode.USB -> "USB (partage de connexion)"
}

fun Mode.description(): String = when (this) {
    Mode.BLUETOOTH -> "RFCOMM sécurisé — avec le compagnon"
    Mode.WIFI -> "Réseau local — avec le compagnon"
    Mode.USB -> "Câble USB — avec le compagnon"
}
