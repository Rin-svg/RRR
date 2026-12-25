package com.rrr.app.compatibility

/**
 * Matrice de compatibilité du README : périphérique x mode de connexion x capacités du téléphone.
 * Aucun effet de bord.
 */
class CompatibilityMatrix : CompatibilityChecker {

    override fun check(
        device: Device,
        mode: Mode,
    ): CompatibilityResult {
        if (device == Device.PS3) {
            return CompatibilityResult.Incompatible(IncompatibilityCode.PS3_UNSUPPORTED)
        }
        return CompatibilityResult.Compatible
    }

    /** Vrai si le compagnon Windows est obligatoire pour ce couple périphérique / mode. */
    fun requiresCompanion(device: Device, mode: Mode): Boolean =
        device != Device.PS3 && mode in Mode.entries

    /** Vrai si le périphérique est une manette (toutes ont besoin du compagnon). */
    fun isGamepad(device: Device): Boolean = when (device) {
        Device.XBOX, Device.PS3, Device.PS4, Device.PS5 -> true
        Device.KEYBOARD, Device.MOUSE -> false
    }

}
