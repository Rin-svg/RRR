package com.rrr.app.ui.control

import android.content.Context
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sign

/**
 * Réglages de confort tactile mémorisés (§10.5).
 * Les valeurs par défaut reproduisent exactement le comportement initial de l'application.
 */
data class ComfortSettings(
    val deadzone: Float = DEFAULT_DEADZONE,
    val curveExponent: Float = DEFAULT_CURVE_EXPONENT,
    val stickTravelScale: Float = DEFAULT_STICK_TRAVEL_SCALE,
    val buttonSizeScale: Float = DEFAULT_BUTTON_SIZE_SCALE,
    val slideThresholdScale: Float = DEFAULT_SLIDE_THRESHOLD_SCALE,
) {
    fun normalized(): ComfortSettings = ComfortSettings(
        deadzone = deadzone.coerceIn(0f, MAX_DEADZONE),
        curveExponent = curveExponent.coerceIn(MIN_CURVE_EXPONENT, MAX_CURVE_EXPONENT),
        stickTravelScale = stickTravelScale.coerceIn(MIN_STICK_TRAVEL_SCALE, MAX_STICK_TRAVEL_SCALE),
        buttonSizeScale = buttonSizeScale.coerceIn(MIN_BUTTON_SIZE_SCALE, MAX_BUTTON_SIZE_SCALE),
        slideThresholdScale = slideThresholdScale.coerceIn(MIN_SLIDE_THRESHOLD_SCALE, MAX_SLIDE_THRESHOLD_SCALE),
    )

    companion object {
        const val DEFAULT_DEADZONE = 0f
        const val MAX_DEADZONE = 0.35f
        const val DEFAULT_CURVE_EXPONENT = 1.0f
        const val MIN_CURVE_EXPONENT = 0.5f
        const val MAX_CURVE_EXPONENT = 3.0f
        const val DEFAULT_STICK_TRAVEL_SCALE = 1.0f
        const val MIN_STICK_TRAVEL_SCALE = 0.7f
        const val MAX_STICK_TRAVEL_SCALE = 1.3f
        const val DEFAULT_BUTTON_SIZE_SCALE = 1.0f
        const val MIN_BUTTON_SIZE_SCALE = 0.8f
        const val MAX_BUTTON_SIZE_SCALE = 1.25f
        const val DEFAULT_SLIDE_THRESHOLD_SCALE = 1.0f
        const val MIN_SLIDE_THRESHOLD_SCALE = 0.6f
        const val MAX_SLIDE_THRESHOLD_SCALE = 1.4f
    }
}

/**
 * Courbe de réponse analogique pure et testable (§10.5).
 * Garantit : 0 -> 0, 1 -> 1, -1 -> -1, et strictement croissante hors zone morte.
 */
fun applyStickResponseCurve(
    raw: Float,
    deadzone: Float = ComfortSettings.DEFAULT_DEADZONE,
    curveExponent: Float = ComfortSettings.DEFAULT_CURVE_EXPONENT,
): Float {
    val dz = deadzone.coerceIn(0f, ComfortSettings.MAX_DEADZONE)
    val exp = curveExponent.coerceIn(ComfortSettings.MIN_CURVE_EXPONENT, ComfortSettings.MAX_CURVE_EXPONENT)
    val magnitude = abs(raw).coerceIn(0f, 1f)
    if (magnitude <= dz || magnitude == 0f) return 0f
    if (magnitude >= 1f) return sign(raw)
    val normalized = ((magnitude - dz) / (1f - dz)).coerceIn(0f, 1f)
    val curved = normalized.pow(exp).coerceIn(0f, 1f)
    return sign(raw) * curved
}

/** Persistance SharedPreferences des réglages de confort tactile. */
class ComfortSettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): ComfortSettings = ComfortSettings(
        deadzone = prefs.getFloat(KEY_DEADZONE, ComfortSettings.DEFAULT_DEADZONE),
        curveExponent = prefs.getFloat(KEY_CURVE, ComfortSettings.DEFAULT_CURVE_EXPONENT),
        stickTravelScale = prefs.getFloat(KEY_STICK_TRAVEL, ComfortSettings.DEFAULT_STICK_TRAVEL_SCALE),
        buttonSizeScale = prefs.getFloat(KEY_BUTTON_SIZE, ComfortSettings.DEFAULT_BUTTON_SIZE_SCALE),
        slideThresholdScale = prefs.getFloat(KEY_SLIDE_THRESHOLD, ComfortSettings.DEFAULT_SLIDE_THRESHOLD_SCALE),
    ).normalized()

    fun save(settings: ComfortSettings) {
        val clean = settings.normalized()
        prefs.edit()
            .putFloat(KEY_DEADZONE, clean.deadzone)
            .putFloat(KEY_CURVE, clean.curveExponent)
            .putFloat(KEY_STICK_TRAVEL, clean.stickTravelScale)
            .putFloat(KEY_BUTTON_SIZE, clean.buttonSizeScale)
            .putFloat(KEY_SLIDE_THRESHOLD, clean.slideThresholdScale)
            .apply()
    }

    fun reset(): ComfortSettings {
        val defaults = ComfortSettings()
        prefs.edit().clear().apply()
        return defaults
    }

    companion object {
        private const val PREFS_NAME = "rrr_comfort_settings"
        private const val KEY_DEADZONE = "deadzone"
        private const val KEY_CURVE = "curve_exponent"
        private const val KEY_STICK_TRAVEL = "stick_travel_scale"
        private const val KEY_BUTTON_SIZE = "button_size_scale"
        private const val KEY_SLIDE_THRESHOLD = "slide_threshold_scale"
    }
}
