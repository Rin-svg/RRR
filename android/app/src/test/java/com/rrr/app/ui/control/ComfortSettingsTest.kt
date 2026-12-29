package com.rrr.app.ui.control

import com.rrr.app.emulation.GamepadButton
import com.rrr.app.ui.control.gamepad.HitZone
import com.rrr.app.ui.control.gamepad.MAX_SLIDE_THRESHOLD
import com.rrr.app.ui.control.gamepad.MIN_SLIDE_THRESHOLD
import com.rrr.app.ui.control.gamepad.SLIDE_THRESHOLD
import com.rrr.app.ui.control.gamepad.SlideChord
import com.rrr.app.ui.control.gamepad.SlideChordState
import com.rrr.app.ui.control.gamepad.SlideGroup
import com.rrr.app.ui.control.gamepad.effectiveSlideThreshold
import com.rrr.app.ui.control.gamepad.slideBit
import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComfortSettingsTest {
    @Test
    fun curve_mapsZeroToZero_oneToOne_andIsMonotonicallyIncreasing() {
        val exponents = listOf(0.5f, 1.0f, 1.6f, 2.5f)
        val deadzones = listOf(0f, 0.08f, 0.2f)

        for (dz in deadzones) {
            for (exp in exponents) {
                assertEquals(0f, applyStickResponseCurve(0f, dz, exp), 0.0001f)
                assertEquals(1f, applyStickResponseCurve(1f, dz, exp), 0.0001f)
                assertEquals(-1f, applyStickResponseCurve(-1f, dz, exp), 0.0001f)

                var previous = -1f
                for (step in 0..100) {
                    val x = step / 100f
                    val y = applyStickResponseCurve(x, dz, exp)
                    assertTrue("Curve must be non-decreasing at x=$x (dz=$dz, exp=$exp)", y >= previous)
                    previous = y
                }
            }
        }
    }

    @Test
    fun defaults_reproduceLinearIdentity() {
        val defaults = ComfortSettings()
        assertEquals(0.5f, applyStickResponseCurve(0.5f, defaults.deadzone, defaults.curveExponent), 0.0001f)
        assertEquals(-0.25f, applyStickResponseCurve(-0.25f, defaults.deadzone, defaults.curveExponent), 0.0001f)
    }

    @Test
    fun slideThreshold_isDynamicWith85PercentDefaultAndClamped() {
        assertEquals(SLIDE_THRESHOLD, effectiveSlideThreshold(ComfortSettings.DEFAULT_SLIDE_THRESHOLD_SCALE), 0.0001f)
        assertEquals(MIN_SLIDE_THRESHOLD, effectiveSlideThreshold(0.1f), 0.0001f)
        assertEquals(MAX_SLIDE_THRESHOLD, effectiveSlideThreshold(2.5f), 0.0001f)

        val btnA = HitZone.Button(GamepadButton.A, Offset(0f, 0f), radius = 100f)
        val btnB = HitZone.Button(GamepadButton.B, Offset(200f, 0f), radius = 100f)
        val zones = listOf(btnA, btnB)

        // Point à 75 % du rayon de B (distance = 75 px).
        val grazingB = Offset(125f, 0f)
        assertTrue(SlideChord.insideSlide(btnB, grazingB, SLIDE_THRESHOLD))
        assertFalse(SlideChord.insideSlide(btnB, grazingB, effectiveSlideThreshold(0.7f))) // 59.5 %

        val chordStrict = SlideChordState(SlideGroup.FACE, btnA)
        chordStrict.begin(zones)
        chordStrict.move(grazingB, zones, effectiveSlideThreshold(0.7f))
        assertEquals(0, chordStrict.addedMask)

        val chordDefault = SlideChordState(SlideGroup.FACE, btnA)
        chordDefault.begin(zones)
        chordDefault.move(grazingB, zones, effectiveSlideThreshold(1.0f))
        assertEquals(slideBit(GamepadButton.B), chordDefault.addedMask)

        // Point à 100 % du rayon de B : ignoré à 85 %, capturé à un seuil élargi (scale 1.3 -> 110.5 %).
        val edgeB = Offset(100f, 0f)
        assertFalse(SlideChord.insideSlide(btnB, edgeB, SLIDE_THRESHOLD))
        assertTrue(SlideChord.insideSlide(btnB, edgeB, effectiveSlideThreshold(1.3f)))
    }
}
