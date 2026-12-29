package com.rrr.app.ui

import com.rrr.app.compatibility.Device
import com.rrr.app.connection.Device as ConnectionDevice
import com.rrr.app.connection.Target
import com.rrr.app.ui.control.PcModeStorage
import com.rrr.app.ui.control.XboxFallbackStore
import com.rrr.app.ui.control.gamepad.GamepadViewport
import com.rrr.app.ui.control.gamepad.HitZone
import com.rrr.app.ui.control.gamepad.buildPlayStationHitZones
import com.rrr.app.ui.control.gamepad.controlIdOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayStationPcModeTest {
    private class InMemoryPcModeStorage : PcModeStorage {
        private val values = mutableMapOf<String, Boolean>()

        override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
            values[key] ?: defaultValue

        override fun putBoolean(key: String, value: Boolean) {
            values[key] = value
        }
    }

    @Test
    fun ps4AndPs5_roundTripBetweenPlayStationAndXboxWireProfiles() {
        val ps = PlayStationPcMode.PLAYSTATION
        assertEquals(ConnectionDevice.PS4, ps.toConnectionDevice(Device.PS4))
        assertEquals(ConnectionDevice.PS5, ps.toConnectionDevice(Device.PS5))

        val xbox = ps.toggled()
        assertEquals(PlayStationPcMode.XBOX, xbox)
        assertEquals(ConnectionDevice.XBOX, xbox.toConnectionDevice(Device.PS4))
        assertEquals(ConnectionDevice.XBOX, xbox.toConnectionDevice(Device.PS5))

        val backToPs = xbox.toggled()
        assertEquals(PlayStationPcMode.PLAYSTATION, backToPs)
        assertEquals(ConnectionDevice.PS4, backToPs.toConnectionDevice(Device.PS4))
        assertEquals(ConnectionDevice.PS5, backToPs.toConnectionDevice(Device.PS5))
    }

    @Test
    fun store_persistsModePerPcIndependently_andTogglesBack() {
        val store = XboxFallbackStore(InMemoryPcModeStorage())
        val pcA = Target(name = "PC Bureau", address = "192.168.1.10", companionId = "id-pc-a")
        val pcB = Target(name = "PC Salon", address = "192.168.1.20", companionId = "id-pc-b")

        assertEquals(PlayStationPcMode.PLAYSTATION, store.pcModeFor(pcA))
        assertEquals(PlayStationPcMode.PLAYSTATION, store.pcModeFor(pcB))

        store.setPcMode(pcA, PlayStationPcMode.XBOX)
        assertEquals(PlayStationPcMode.XBOX, store.pcModeFor(pcA))
        assertFalse("Les clés PS et Arcade sont désormais indépendantes", store.prefersXboxFallback(pcA))
        assertEquals(PlayStationPcMode.PLAYSTATION, store.pcModeFor(pcB))
        assertFalse(store.prefersXboxFallback(pcB))

        // Retour au mode PlayStation uniquement sur PC A.
        store.setPcMode(pcA, PlayStationPcMode.PLAYSTATION)
        assertEquals(PlayStationPcMode.PLAYSTATION, store.pcModeFor(pcA))
        assertFalse(store.prefersXboxFallback(pcA))
    }

    @Test
    fun labelsAndNotices_useClearNonTechnicalFrench() {
        assertEquals("Mode PC : PlayStation", PlayStationPcMode.PLAYSTATION.pillLabel)
        assertEquals("Mode PC : Xbox", PlayStationPcMode.XBOX.pillLabel)

        val forbiddenTerms = listOf("xinput", "directinput", "hid")
        for (mode in PlayStationPcMode.entries) {
            val combined = "${mode.pillLabel} ${mode.noticeMessage}".lowercase()
            for (term in forbiddenTerms) {
                assertFalse("Term '$term' must not appear in '$combined'", term in combined)
            }
        }
    }

    @Test
    fun psPcModeAndArcadeFallback_useIndependentKeys() {
        val store = XboxFallbackStore(InMemoryPcModeStorage())
        val pc = Target(name = "PC Jeu", address = "192.168.1.10", companionId = "id-pc-jeu")

        store.setPcMode(pc, PlayStationPcMode.XBOX)
        assertEquals(PlayStationPcMode.XBOX, store.pcModeFor(pc))
        assertFalse("Mode PC PS ne doit pas forcer le repli Arcade", store.prefersXboxFallback(pc))

        store.setXboxFallback(pc, true)
        assertTrue(store.prefersXboxFallback(pc))
        store.setPcMode(pc, PlayStationPcMode.PLAYSTATION)
        assertEquals(PlayStationPcMode.PLAYSTATION, store.pcModeFor(pc))
        assertTrue("Revenir en PlayStation ne doit pas effacer le repli Arcade", store.prefersXboxFallback(pc))
    }

    @Test
    fun sticksDoNotOverlapDpadFaceOrMute_onPs4Ps5AndXbox() {
        val viewports = listOf(
            // Écran compact (wingSpread = 0)
            GamepadViewport.compute(widthPx = 1000f, heightPx = 540f, safeLeftPx = 0f, safeRightPx = 0f),
            // Téléphone large (wingSpread > 0)
            GamepadViewport.compute(widthPx = 2400f, heightPx = 1080f, safeLeftPx = 0f, safeRightPx = 0f),
        )
        for (vp in viewports) {
            val sets = listOf(
                "PS4" to buildPlayStationHitZones(vp, isPs5 = false),
                "PS5" to buildPlayStationHitZones(vp, isPs5 = true),
                "Xbox" to com.rrr.app.ui.control.gamepad.buildXboxHitZones(vp),
            )
            // Marge de groupe équivalente à 4 dp à l'échelle compacte (pire cas).
            val groupMargin = 4f / vp.scale
            for ((name, zones) in sets) {
                val sticks = zones.filterIsInstance<HitZone.Stick>()
                val dpad = zones.filterIsInstance<HitZone.Dpad>().single()
                val circles = zones.filterIsInstance<HitZone.Button>()
                for (stick in sticks) {
                    val dpadDist = kotlin.math.hypot(stick.center.x - dpad.center.x, stick.center.y - dpad.center.y)
                    assertTrue(
                        "$name: stick (${stick.isLeft}) chevauche le D-pad ($dpadDist <= ${stick.radius + dpad.outerRadius})",
                        dpadDist > stick.radius + dpad.outerRadius,
                    )
                    for (btn in circles) {
                        val btnDist = kotlin.math.hypot(stick.center.x - btn.center.x, stick.center.y - btn.center.y)
                        assertTrue(
                            "$name: stick (${stick.isLeft}) chevauche ${btn.button} ($btnDist <= ${stick.radius + btn.radius})",
                            btnDist > stick.radius + btn.radius,
                        )
                    }
                }

                // Vérifie que Carré (X), Croix (A), Rond (B) et Triangle (Y) restent tous
                // atteignables même avec la marge de groupe de 4 dp.
                if (name == "PS4" || name == "PS5") {
                    for (btnId in listOf(
                        com.rrr.app.emulation.GamepadButton.X,
                        com.rrr.app.emulation.GamepadButton.A,
                        com.rrr.app.emulation.GamepadButton.B,
                        com.rrr.app.emulation.GamepadButton.Y,
                    )) {
                        val btnZone = circles.first { it.button == btnId }
                        val edgePoints = listOf(
                            btnZone.center,
                            androidx.compose.ui.geometry.Offset(btnZone.center.x, btnZone.center.y - btnZone.radius + 1f),
                            androidx.compose.ui.geometry.Offset(btnZone.center.x, btnZone.center.y + btnZone.radius - 1f),
                            androidx.compose.ui.geometry.Offset(btnZone.center.x - btnZone.radius + 1f, btnZone.center.y),
                            androidx.compose.ui.geometry.Offset(btnZone.center.x + btnZone.radius - 1f, btnZone.center.y),
                        )
                        for (pt in edgePoints) {
                            val claimed = com.rrr.app.ui.control.gamepad.SlideChord.claimZone(
                                zones,
                                pt,
                                groupMargin = groupMargin,
                            )
                            assertEquals(
                                "$name: point ($pt) sur $btnId volé par $claimed (marge=$groupMargin)",
                                btnZone,
                                claimed,
                            )
                        }
                    }
                }
            }
        }
    }

    @Test
    fun bottomDock_exposesTogglePcModeNextToCustomizeOnPs4AndPs5() {
        val viewport = GamepadViewport.compute(widthPx = 2400f, heightPx = 1080f, safeLeftPx = 0f, safeRightPx = 0f)
        for (isPs5 in listOf(false, true)) {
            val zones = buildPlayStationHitZones(viewport, isPs5 = isPs5)
            val toggle = zones.filterIsInstance<HitZone.TogglePcMode>().singleOrNull()
            val customize = zones.filterIsInstance<HitZone.Customize>().single()
            assertNotNull("TogglePcMode manquant (isPs5=$isPs5)", toggle)
            assertTrue(toggle!!.rect.top >= 488f)
            assertTrue("TogglePcMode doit être à côté de Personnaliser", toggle.rect.right <= customize.rect.left)
            assertNull(controlIdOf(toggle))
        }
    }
}
