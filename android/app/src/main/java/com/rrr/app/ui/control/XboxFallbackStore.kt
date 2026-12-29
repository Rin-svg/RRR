package com.rrr.app.ui.control

import android.content.Context
import com.rrr.app.connection.Target
import com.rrr.app.ui.PlayStationPcMode

/** Stockage booléen minimal par clé, injectable pour les tests unitaires JVM. */
interface PcModeStorage {
    fun getBoolean(key: String, defaultValue: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
}

/**
 * Mémorise par PC le mode reconnu par Windows pour les manettes PlayStation (et le repli
 * Xbox pour l'Arcade DS4 si le pilote natif est absent, §6.7).
 */
class XboxFallbackStore(
    private val storage: PcModeStorage,
) {
    constructor(context: Context) : this(
        SharedPrefsPcModeStorage(context.applicationContext),
    )

    fun prefersXboxFallback(target: Target): Boolean =
        storage.getBoolean(arcadeFallbackKey(target), false)

    fun setXboxFallback(target: Target, enabled: Boolean) {
        storage.putBoolean(arcadeFallbackKey(target), enabled)
    }

    /** Mode PC mémorisé indépendamment pour les écrans PS4 et PS5 (jamais couplé à l'Arcade). */
    fun pcModeFor(target: Target): PlayStationPcMode =
        if (storage.getBoolean(psPcModeKey(target), false)) PlayStationPcMode.XBOX
        else PlayStationPcMode.PLAYSTATION

    fun setPcMode(target: Target, mode: PlayStationPcMode) {
        storage.putBoolean(psPcModeKey(target), mode == PlayStationPcMode.XBOX)
    }

    private fun arcadeFallbackKey(target: Target): String =
        "xbox_fallback_${target.companionId ?: target.address}"

    private fun psPcModeKey(target: Target): String =
        "ps_pc_mode_${target.companionId ?: target.address}"

    private class SharedPrefsPcModeStorage(context: Context) : PcModeStorage {
        private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
            prefs.getBoolean(key, defaultValue)

        override fun putBoolean(key: String, value: Boolean) {
            prefs.edit().putBoolean(key, value).apply()
        }
    }

    companion object {
        private const val PREFS_NAME = "rrr_xbox_fallback_prefs"
    }
}
