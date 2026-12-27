package com.rrr.app.ui

import com.rrr.app.compatibility.Device
import com.rrr.app.connection.Device as ConnectionDevice

/**
 * Profil exposé au PC par la manette arcade, comme le sélecteur de plateforme d'un vrai
 * stick arcade : une manette Xbox 360 (XInput) ou une DualShock 4 (PS4).
 * Le protocole envoie un identifiant propre à la manette arcade (0x13 ou 0x14) : le compagnon
 * l'annonce comme « Manette arcade », jamais comme une Xbox ou une PS4. Seul le pilote
 * virtuel côté Windows reste le profil compatible choisi (Xbox 360 ou DualShock 4).
 */
enum class ArcadeProfile(val label: String) {
    XBOX("XBOX"),
    PS4("PS4");

    fun toggled(): ArcadeProfile = if (this == XBOX) PS4 else XBOX

    fun toConnectionDevice(): ConnectionDevice = when (this) {
        XBOX -> ConnectionDevice.ARCADE_XBOX
        PS4 -> ConnectionDevice.ARCADE_PS4
    }

    fun toGamepadDevice(): Device = when (this) {
        XBOX -> Device.XBOX
        PS4 -> Device.PS4
    }
}
