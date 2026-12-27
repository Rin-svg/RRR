package com.rrr.app.ui

import android.content.pm.ActivityInfo
import com.rrr.app.ui.control.ControlTab
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Vérifie la règle d'orientation : les manettes restent verrouillées en paysage,
 * les écrans clavier et souris autorisent Portrait/Paysage avec bascule manuelle.
 */
class ControlOrientationPolicyTest {

    @Test
    fun gamepadStaysLockedToSensorLandscape() {
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            ControlOrientationPolicy.desiredOrientation(ControlTab.GAMEPAD),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            ControlOrientationPolicy.desiredOrientation(ControlTab.GAMEPAD, ActivityInfo.SCREEN_ORIENTATION_PORTRAIT),
        )
    }

    @Test
    fun keyboardAndMouseAllowUnspecifiedByDefaultAndHonorManualToggle() {
        for (tab in listOf(ControlTab.KEYBOARD, ControlTab.MOUSE)) {
            assertEquals(
                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
                ControlOrientationPolicy.desiredOrientation(tab),
            )
            assertEquals(
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
                ControlOrientationPolicy.desiredOrientation(tab, ActivityInfo.SCREEN_ORIENTATION_PORTRAIT),
            )
            assertEquals(
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
                ControlOrientationPolicy.desiredOrientation(tab, ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE),
            )
        }
    }

    @Test
    fun toggleOrientationSwitchesPortraitAndLandscape() {
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            ControlOrientationPolicy.toggleOrientation(currentlyPortrait = false),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            ControlOrientationPolicy.toggleOrientation(currentlyPortrait = true),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            ControlOrientationPolicy.toggleMouseOrientation(currentlyPortrait = false),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            ControlOrientationPolicy.toggleMouseOrientation(currentlyPortrait = true),
        )
    }
}
