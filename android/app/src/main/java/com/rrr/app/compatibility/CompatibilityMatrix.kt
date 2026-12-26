package com.rrr.app.compatibility

/**
 * Matrice de compatibilité du README : périphérique x mode de connexion x capacités du téléphone.
 * Aucun effet de bord.
 */
class CompatibilityMatrix : CompatibilityChecker {

    override fun check(
        device: Device,
        mode: Mode,
    ): CompatibilityResult = CompatibilityResult.Compatible

    /** Vrai si le compagnon Windows est obligatoire pour ce couple périphérique / mode. */
    fun requiresCompanion(device: Device, mode: Mode): Boolean = mode in Mode.entries

    /** Vrai si le périphérique est une manette (toutes ont besoin du compagnon). */
    fun isGamepad(device: Device): Boolean = when (device) {
        Device.XBOX, Device.ARCADE, Device.PS4, Device.PS5 -> true
        Device.KEYBOARD, Device.MOUSE -> false
    }

}
