package com.rrr.app.ui.control.gamepad

import androidx.compose.ui.geometry.Offset
import com.rrr.app.compatibility.Device
import com.rrr.app.emulation.GamepadButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests unitaires pour la personnalisation des touches :
 * sauvegarde / chargement par profil, Reset, bornage écran & échelle (0.70x..1.50x),
 * liste exacte des éléments éditables et synchronisation des HitZones (SlideChord & sticks).
 */
class GamepadLayoutConfigTest {

    private class FakeLayoutStore : GamepadLayoutStore {
        private val raw = mutableMapOf<Device, String>()
        override fun load(device: Device): GamepadLayoutConfig = GamepadLayoutConfig.decode(raw[device])
        override fun save(device: Device, config: GamepadLayoutConfig) {
            val encoded = config.encode()
            if (encoded.isEmpty()) raw.remove(device) else raw[device] = encoded
        }
        override fun reset(device: Device) {
            raw.remove(device)
        }
    }

    private val viewport = GamepadViewport.compute(widthPx = 2400f, heightPx = 1080f, safeLeftPx = 0f, safeRightPx = 0f)

    @Test
    fun saveLoadAndResetAreIsolatedPerProfile() {
        val store = FakeLayoutStore()
        val xboxCfg = GamepadLayoutConfig.EMPTY
            .withTransform(GamepadControlId.LEFT_STICK, ControlTransform(offsetX = 24f, offsetY = -12f, scale = 1.25f))
            .withTransform(GamepadControlId.R2, ControlTransform(offsetX = -10f, offsetY = 18f, scale = 0.85f))
        val ps5Cfg = GamepadLayoutConfig.EMPTY
            .withTransform(GamepadControlId.FACE_CLUSTER, ControlTransform(offsetX = -20f, offsetY = 15f, scale = 1.15f))

        store.save(Device.XBOX, xboxCfg)
        store.save(Device.PS5, ps5Cfg)

        val loadedXbox = store.load(Device.XBOX)
        val loadedPs5 = store.load(Device.PS5)
        val loadedPs4 = store.load(Device.PS4)

        assertEquals(ControlTransform(24f, -12f, 1.25f), loadedXbox.transformOf(GamepadControlId.LEFT_STICK))
        assertEquals(ControlTransform(-10f, 18f, 0.85f), loadedXbox.transformOf(GamepadControlId.R2))
        assertEquals(ControlTransform.IDENTITY, loadedXbox.transformOf(GamepadControlId.FACE_CLUSTER))
        assertEquals(ControlTransform(-20f, 15f, 1.15f), loadedPs5.transformOf(GamepadControlId.FACE_CLUSTER))
        assertEquals(GamepadLayoutConfig.EMPTY, loadedPs4)

        // Reset Xbox uniquement : PS5 reste intact.
        store.reset(Device.XBOX)
        assertEquals(GamepadLayoutConfig.EMPTY, store.load(Device.XBOX))
        assertEquals(ControlTransform(-20f, 15f, 1.15f), store.load(Device.PS5).transformOf(GamepadControlId.FACE_CLUSTER))
    }

    @Test
    fun scaleIsClampedBetween070And150AndMalformedDecodeIsIgnored() {
        val cfg = GamepadLayoutConfig.EMPTY
            .withTransform(GamepadControlId.DPAD, ControlTransform(0f, 0f, 0.25f))
            .withTransform(GamepadControlId.L1, ControlTransform(0f, 0f, 2.40f))

        assertEquals(ControlTransform.MIN_SCALE, cfg.transformOf(GamepadControlId.DPAD).scale, 0.001f)
        assertEquals(ControlTransform.MAX_SCALE, cfg.transformOf(GamepadControlId.L1).scale, 0.001f)

        val decoded = GamepadLayoutConfig.decode("BAD_ENTRY;LEFT_STICK:10:20:3.0;UNKNOWN:1:2:1;R1:NaN:0:1;L2:5:-4:0.5")
        assertEquals(ControlTransform.MAX_SCALE, decoded.transformOf(GamepadControlId.LEFT_STICK).scale, 0.001f)
        assertEquals(ControlTransform.MIN_SCALE, decoded.transformOf(GamepadControlId.L2).scale, 0.001f)
        assertEquals(ControlTransform.IDENTITY, decoded.transformOf(GamepadControlId.R1))
    }

    @Test
    fun clampToViewportKeepsControlsInsideScreenBounds() {
        val baseZones = buildXboxHitZones(viewport)
        val geoms = buildControlGeometries(baseZones)
        val extreme = GamepadLayoutConfig.EMPTY
            .withTransform(GamepadControlId.LEFT_STICK, ControlTransform(offsetX = -9999f, offsetY = -9999f, scale = 1.50f))
            .withTransform(GamepadControlId.FACE_CLUSTER, ControlTransform(offsetX = 9999f, offsetY = 9999f, scale = 1.30f))

        val clamped = extreme.clampToViewport(geoms, viewport, margin = 8f)
        val lsBounds = transformedBoundsOf(GamepadControlId.LEFT_STICK, geoms, clamped)
        val faceBounds = transformedBoundsOf(GamepadControlId.FACE_CLUSTER, geoms, clamped)

        assertNotNull(lsBounds)
        assertNotNull(faceBounds)
        assertTrue(lsBounds!!.left >= viewport.designMinX + 7.9f)
        assertTrue(lsBounds.top >= viewport.designMinY + 7.9f)
        assertTrue(faceBounds!!.right <= viewport.designMaxX - 7.9f)
        assertTrue(faceBounds.bottom <= viewport.designMaxY - 7.9f)
    }

    @Test
    fun onlyRequestedControlsAreEditableAndHitZonesStaySynchronized() {
        val baseZones = buildPlayStationHitZones(viewport, isPs5 = true)
        val geoms = buildControlGeometries(baseZones)

        assertEquals(editableControlIdsFor(Device.PS5), geoms.keys)
        // Guide, Back, Start, Touchpad, Dock ne sont PAS éditables.
        assertNull(controlIdOf(baseZones.filterIsInstance<HitZone.Button>().first { it.button == GamepadButton.GUIDE }))
        assertNull(controlIdOf(baseZones.filterIsInstance<HitZone.Button>().first { it.button == GamepadButton.BACK }))
        assertNull(controlIdOf(baseZones.filterIsInstance<HitZone.OpenKeyboard>().first()))
        assertNull(controlIdOf(baseZones.filterIsInstance<HitZone.Disconnect>().first()))

        val layout = GamepadLayoutConfig.EMPTY
            .withTransform(GamepadControlId.FACE_CLUSTER, ControlTransform(offsetX = -40f, offsetY = -20f, scale = 1.20f))
            .withTransform(GamepadControlId.RIGHT_STICK, ControlTransform(offsetX = 30f, offsetY = -15f, scale = 0.80f))

        val transformed = applyLayoutToHitZones(baseZones, geoms, layout)
        val baseCross = baseZones.filterIsInstance<HitZone.Button>().first { it.button == GamepadButton.A }
        val newCross = transformed.filterIsInstance<HitZone.Button>().first { it.button == GamepadButton.A }
        val faceGeom = geoms.getValue(GamepadControlId.FACE_CLUSTER)

        assertEquals(layout.transformOf(GamepadControlId.FACE_CLUSTER).applyToPoint(baseCross.center, faceGeom.pivot), newCross.center)
        assertEquals(baseCross.radius * 1.20f, newCross.radius, 0.001f)

        val baseRStick = baseZones.filterIsInstance<HitZone.Stick>().first { !it.isLeft }
        val newRStick = transformed.filterIsInstance<HitZone.Stick>().first { !it.isLeft }
        assertEquals(baseRStick.center + Offset(30f, -15f), newRStick.center)
        assertEquals(baseRStick.radius * 0.80f, newRStick.radius, 0.001f)

        // Reset remet immédiatement les HitZones à leur position exacte d'origine.
        val afterReset = applyLayoutToHitZones(baseZones, geoms, layout.reset())
        val resetCross = afterReset.filterIsInstance<HitZone.Button>().first { it.button == GamepadButton.A }
        assertEquals(baseCross, resetCross)
        assertFalse(layout.reset().transforms.isNotEmpty())
    }

    @Test
    fun visualControlGeometriesAlignExactlyWithR3AndRsOnAllControllers() {
        for (device in listOf(Device.XBOX, Device.PS4, Device.PS5)) {
            val baseZones = when (device) {
                Device.XBOX -> buildXboxHitZones(viewport)
                Device.PS5 -> buildPlayStationHitZones(viewport, isPs5 = true)
                else -> buildPlayStationHitZones(viewport, isPs5 = false)
            }
            val visual = buildVisualControlGeometries(device, viewport)
            assertEquals("$device: 10 contrôles éditables attendus", editableControlIdsFor(device), visual.keys)

            // R3 / RS : le cadre pointillé doit être parfaitement centré sur la HitZone réelle.
            val rsZone = baseZones.filterIsInstance<HitZone.RectButton>().first { it.button == GamepadButton.RS }
            val rsGeom = visual.getValue(GamepadControlId.R3)
            assertEquals("$device: pivot R3/RS", rsZone.rect.center, rsGeom.pivot)
            assertEquals("$device: largeur R3/RS", rsZone.rect.width - 4f, rsGeom.baseBounds.width, 0.01f)
            assertEquals("$device: hauteur R3/RS", rsZone.rect.height - 4f, rsGeom.baseBounds.height, 0.01f)

            // Le bouton « Personnaliser » doit exister dans la barre inférieure et ne pas être éditable.
            val customizeZone = baseZones.filterIsInstance<HitZone.Customize>().single()
            assertTrue("$device: Customize doit être dans la barre du bas", customizeZone.rect.top >= 488f)
            assertNull(controlIdOf(customizeZone))
        }
    }

    @Test
    fun touchSelectsAndDragsDirectlyWithExactDeltaAndNoPinch() {
        val visual = buildVisualControlGeometries(Device.PS5, viewport)
        val gesture = GamepadEditGestureState()
        val r3Geom = visual.getValue(GamepadControlId.R3)
        val start = r3Geom.pivot

        // 1. Toucher R3 le sélectionne immédiatement et démarre le glissé à 1 doigt.
        val selected = gesture.onFirstPointerDown(start, visual, GamepadLayoutConfig.EMPTY)
        assertEquals(GamepadControlId.R3, selected)
        assertEquals(selected, gesture.selectedId)

        // 2. Déplacement en temps réel : delta exact = position - previousPosition.
        val p1 = start + Offset(30f, -20f)
        val moved1 = gesture.onPointersUpdate(listOf(p1), visual, GamepadLayoutConfig.EMPTY, viewport)!!
        assertEquals(ControlTransform(30f, -20f, 1f), moved1.transformOf(GamepadControlId.R3))

        val p2 = p1 + Offset(-12f, 35f)
        val moved2 = gesture.onPointersUpdate(listOf(p2), visual, moved1, viewport)!!
        assertEquals(ControlTransform(18f, 15f, 1f), moved2.transformOf(GamepadControlId.R3))

        // 3. Pincement supprimé : deux doigts ne changent jamais l'échelle.
        val twoFingers = gesture.onPointersUpdate(
            activePositions = listOf(p2, p2 + Offset(140f, 0f)),
            geometries = visual,
            layout = moved2,
            viewport = viewport,
        )
        assertNull(twoFingers)
        assertEquals(1f, moved2.transformOf(GamepadControlId.R3).scale, 0.001f)

        // 4. Le déplacement reste borné pour rester dans l'écran.
        val drag = GamepadEditGestureState()
        drag.onFirstPointerDown(start, visual, GamepadLayoutConfig.EMPTY)
        val far = start + Offset(5000f, 5000f)
        val clamped = drag.onPointersUpdate(listOf(far), visual, GamepadLayoutConfig.EMPTY, viewport)!!
        val bounds = transformedBoundsOf(GamepadControlId.R3, visual, clamped)!!
        assertTrue(bounds.right <= viewport.designMaxX - 7.9f)
        assertTrue(bounds.bottom <= viewport.designMaxY - 7.9f)

        // 5. Reset remet tout à l'état initial.
        assertFalse(moved2.reset().transforms.isNotEmpty())
    }

    @Test
    fun sizeSliderAndPlusMinusButtonsResizeSelectedControlBetween070And150WithoutPinch() {
        val visual = buildVisualControlGeometries(Device.PS5, viewport)
        val base = GamepadLayoutConfig.EMPTY
            .withTransform(GamepadControlId.LEFT_STICK, ControlTransform(offsetX = 10f, offsetY = -6f, scale = 1f))

        // Curseur de taille : valeur absolue 1.40x.
        val zoomed = base.withScale(GamepadControlId.LEFT_STICK, 1.40f, visual, viewport)
        assertEquals(1.40f, zoomed.transformOf(GamepadControlId.LEFT_STICK).scale, 0.001f)
        assertEquals(10f, zoomed.transformOf(GamepadControlId.LEFT_STICK).offsetX, 0.001f)

        // Bouton + : borné à 1.50x max.
        var cfg = zoomed
        repeat(3) { cfg = cfg.adjustScale(GamepadControlId.LEFT_STICK, 0.05f, visual, viewport) }
        assertEquals(ControlTransform.MAX_SCALE, cfg.transformOf(GamepadControlId.LEFT_STICK).scale, 0.001f)

        // Bouton - : borné à 0.70x min.
        repeat(20) { cfg = cfg.adjustScale(GamepadControlId.LEFT_STICK, -0.05f, visual, viewport) }
        assertEquals(ControlTransform.MIN_SCALE, cfg.transformOf(GamepadControlId.LEFT_STICK).scale, 0.001f)

        // Le redimensionnement ne modifie pas les autres éléments et reste dans l'écran.
        assertEquals(ControlTransform.IDENTITY, zoomed.transformOf(GamepadControlId.R3))
        val bounds = transformedBoundsOf(GamepadControlId.LEFT_STICK, visual, zoomed)!!
        assertTrue(bounds.left >= viewport.designMinX + 7.9f)
        assertTrue(bounds.right <= viewport.designMaxX - 7.9f)
        assertTrue(bounds.top >= viewport.designMinY + 7.9f)
        assertTrue(bounds.bottom <= viewport.designMaxY - 7.9f)
    }

    @Test
    fun ps5HasSingleFunctionalMicButtonAndNoDuplicateBesideRightStick() {
        val ps5Zones = buildPlayStationHitZones(viewport, isPs5 = true)
        val muteZones = ps5Zones.filterIsInstance<HitZone.Button>().filter { it.button == GamepadButton.MUTE }
        val touchpadCircleZones = ps5Zones.filterIsInstance<HitZone.Button>().filter { it.button == GamepadButton.TOUCHPAD }
        assertEquals("Un seul bouton micro sur PS5", 1, muteZones.size)
        assertTrue("Aucun second bouton factice à côté du stick droit sur PS5", touchpadCircleZones.isEmpty())
    }
}
