package com.rrr.app.ui

import com.rrr.app.compatibility.Device
import com.rrr.app.connection.Device as ConnectionDevice

/**
 * Profil exposé au PC par la manette arcade, comme le sélecteur de plateforme d'un vrai
 * stick arcade : une manette Xbox 360 (XInput) ou une DualShock 4 (PS4).
 * Le PC voit alors exactement la même manette virtuelle que pour les profils Xbox et PS4.
 */
enum class ArcadeProfile(val label: String) {
    XBOX("XBOX"),
    PS4("PS4");

    fun toggled(): ArcadeProfile = if (this == XBOX) PS4 else XBOX

    fun toConnectionDevice(): ConnectionDevice = when (this) {
        XBOX -> ConnectionDevice.XBOX
        PS4 -> ConnectionDevice.PS4
    }

    fun toGamepadDevice(): Device = when (this) {
        XBOX -> Device.XBOX
        PS4 -> Device.PS4
    }
}
