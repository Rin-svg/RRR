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
import kotlin.math.hypot

/** Redirection directe PS4 / PS5 / Clavier-Souris, personnalisation et slide-chord Arcade. */
class ArcadeRedirectionAndCustomizationTest {

    private val viewport = GamepadViewport.compute(
        widthPx = 2400f,
        heightPx = 1080f,
        safeLeftPx = 0f,
        safeRightPx = 0f,
    )

    @Test
    fun topBarHasCompactDirectRedirectButtonsForPs4Ps5AndDesktop() {
        val zones = buildArcadeHitZones().filterIsInstance<HitZone.RedirectArcade>()
        assertEquals(
            setOf(ArcadeRedirectTarget.PS4, ArcadeRedirectTarget.PS5, ArcadeRedirectTarget.DESKTOP),
            zones.map { it.target }.toSet(),
        )
        // Capsules compactes alignées dans le bandeau haut, sans chevauchement.
        zones.forEach { zone ->
            assertTrue("${zone.target} dans le bandeau", zone.rect.top >= 20f && zone.rect.bottom <= 58f)
            assertTrue("${zone.target} compact", zone.rect.width <= 170f)
        }
        val sorted = zones.sortedBy { it.rect.left }
        for (i in 0 until sorted.lastIndex) {
            assertTrue("pas de chevauchement", sorted[i].rect.right <= sorted[i + 1].rect.left)
        }
        // L'ancienne bascule XBOX / PS4 n'est plus exposée.
        assertTrue(buildArcadeHitZones().none { it is HitZone.ToggleProfile })
        // Le dock du bas expose bien Clavier/Souris, Personnaliser et Déconnecter.
        assertNotNull(buildArcadeHitZones().filterIsInstance<HitZone.OpenKeyboard>().singleOrNull())
        assertNotNull(buildArcadeHitZones().filterIsInstance<HitZone.Customize>().singleOrNull())
        assertNotNull(buildArcadeHitZones().filterIsInstance<HitZone.Disconnect>().singleOrNull())
    }

    @Test
    fun arcadeCustomizationCoversLeverAndEightActionButtonsWithAlignedFrames() {
        val baseZones = buildArcadeHitZones()
        val geoms = buildControlGeometries(baseZones, Device.ARCADE)
        val expected = editableControlIdsFor(Device.ARCADE)
        assertEquals(expected, geoms.keys)
        assertEquals(9, geoms.size)
        assertTrue(GamepadControlId.LEFT_STICK in geoms)
        listOf(
            GamepadControlId.ARCADE_X, GamepadControlId.ARCADE_Y,
            GamepadControlId.ARCADE_RB, GamepadControlId.ARCADE_LB,
            GamepadControlId.ARCADE_A, GamepadControlId.ARCADE_B,
            GamepadControlId.ARCADE_RT, GamepadControlId.ARCADE_LT,
        ).forEach { assertTrue("$it éditable", it in geoms) }

        // Les cadres visuels épousent exactement les HitZones rendues.
        val visual = buildVisualControlGeometries(Device.ARCADE, viewport)
        assertEquals(expected, visual.keys)
        for (id in expected) {
            assertEquals("pivot $id", geoms.getValue(id).pivot, visual.getValue(id).pivot)
            assertEquals("taille $id", geoms.getValue(id).baseBounds, visual.getValue(id).baseBounds)
        }
        // Les éléments du dock restent fixes.
        assertNull(controlIdOf(baseZones.filterIsInstance<HitZone.Customize>().single(), Device.ARCADE))
        assertNull(controlIdOf(baseZones.filterIsInstance<HitZone.RedirectArcade>().first(), Device.ARCADE))
    }

    @Test
    fun arcadeLayoutMovesAndScalesEachControlAndResetRestoresExactPositions() {
        val baseZones = buildArcadeHitZones()
        val geoms = buildVisualControlGeometries(Device.ARCADE, viewport)
        val layout = GamepadLayoutConfig.EMPTY
            .withTransform(GamepadControlId.LEFT_STICK, ControlTransform(offsetX = 25f, offsetY = -10f, scale = 1.25f))
            .withTransform(GamepadControlId.ARCADE_X, ControlTransform(offsetX = 12f, offsetY = 8f, scale = 0.70f))
            .withTransform(GamepadControlId.ARCADE_LT, ControlTransform(offsetX = -15f, offsetY = 20f, scale = 1.50f))
            .clampToViewport(geoms, viewport)

        val transformed = applyLayoutToHitZones(baseZones, geoms, layout, Device.ARCADE)
        val leverBase = baseZones.filterIsInstance<HitZone.Stick>().single()
        val lever = transformed.filterIsInstance<HitZone.Stick>().single()
        assertEquals(leverBase.center + Offset(25f, -10f), lever.center)
        assertEquals(leverBase.radius * 1.25f, lever.radius, 0.001f)

        fun buttonCenter(zones: List<HitZone>, button: GamepadButton) =
            zones.filterIsInstance<HitZone.Button>().first { it.button == button }.center

        val xBase = buttonCenter(baseZones, GamepadButton.X)
        assertEquals(xBase + Offset(12f, 8f), buttonCenter(transformed, GamepadButton.X))
        val xRadius = transformed.filterIsInstance<HitZone.Button>().first { it.button == GamepadButton.X }.radius
        assertEquals(50f * 0.70f, xRadius, 0.001f)

        val ltBase = buttonCenter(baseZones, GamepadButton.LT)
        assertEquals(ltBase + Offset(-15f, 20f), buttonCenter(transformed, GamepadButton.LT))

        // Chaque bouton est éditable individuellement (pas de cluster fusionné).
        val layoutStore = object : GamepadLayoutStore {
            private val map = mutableMapOf<Device, GamepadLayoutConfig>()
            override fun load(device: Device) = map[device] ?: GamepadLayoutConfig.EMPTY
            override fun save(device: Device, config: GamepadLayoutConfig) { map[device] = config }
            override fun reset(device: Device) { map.remove(device) }
        }
        layoutStore.save(Device.ARCADE, layout)
        layoutStore.save(Device.XBOX, layout)
        layoutStore.reset(Device.ARCADE)
        assertFalse(layoutStore.load(Device.ARCADE).transforms.isNotEmpty())
        assertTrue(layoutStore.load(Device.XBOX).transforms.isNotEmpty())

        val resetZones = applyLayoutToHitZones(baseZones, geoms, layout.reset(), Device.ARCADE)
        assertEquals(xBase, buttonCenter(resetZones, GamepadButton.X))
        assertEquals(leverBase.center, resetZones.filterIsInstance<HitZone.Stick>().single().center)
    }

    @Test
    fun singleFingerDragAndSizeSliderCustomizeArcadeWithoutPinch() {
        val visual = buildVisualControlGeometries(Device.ARCADE, viewport)
        val gesture = GamepadEditGestureState()
        val xCenter = visual.getValue(GamepadControlId.ARCADE_X).pivot
        // Toucher sélectionne immédiatement et démarre le déplacement à 1 doigt.
        assertEquals(GamepadControlId.ARCADE_X, gesture.onFirstPointerDown(xCenter, visual, GamepadLayoutConfig.EMPTY))

        val p1 = xCenter + Offset(15f, -10f)
        val moved = gesture.onPointersUpdate(listOf(p1), visual, GamepadLayoutConfig.EMPTY, viewport)!!
        assertEquals(15f, moved.transformOf(GamepadControlId.ARCADE_X).offsetX, 0.001f)
        assertEquals(-10f, moved.transformOf(GamepadControlId.ARCADE_X).offsetY, 0.001f)

        // Pincement supprimé : un second doigt n'active aucun redimensionnement.
        val pinch = gesture.onPointersUpdate(
            activePositions = listOf(p1, p1 + Offset(140f, 0f)),
            geometries = visual,
            layout = moved,
            viewport = viewport,
        )
        assertNull(pinch)
        assertEquals(1f, moved.transformOf(GamepadControlId.ARCADE_X).scale, 0.001f)

        // Curseur / boutons - et + : 0.70x..1.50x.
        val zoomed = moved.withScale(GamepadControlId.ARCADE_X, 1.40f, visual, viewport)
        assertEquals(1.40f, zoomed.transformOf(GamepadControlId.ARCADE_X).scale, 0.01f)
        val maxed = zoomed.adjustScale(GamepadControlId.ARCADE_X, 0.5f, visual, viewport)
        assertEquals(ControlTransform.MAX_SCALE, maxed.transformOf(GamepadControlId.ARCADE_X).scale, 0.001f)
        val minned = maxed.adjustScale(GamepadControlId.ARCADE_X, -5f, visual, viewport)
        assertEquals(ControlTransform.MIN_SCALE, minned.transformOf(GamepadControlId.ARCADE_X).scale, 0.001f)
        // Les autres boutons arcade ne sont pas modifiés par le redimensionnement.
        assertEquals(ControlTransform.IDENTITY, zoomed.transformOf(GamepadControlId.ARCADE_Y))
    }

    @Test
    fun slideChordOnAllEightArcadeButtonsIsCumulativeUntilRelease() {
        val zones = buildArcadeHitZones()
        fun btn(b: GamepadButton) = zones.filterIsInstance<HitZone.Button>().first { it.button == b }

        val start = btn(GamepadButton.X)
        val state = SlideChordState(SlideGroup.ARCADE, start)
        state.begin(zones)
        state.beginButton(GamepadButton.X)
        assertEquals(setOf(GamepadButton.X), heldButtons(state.heldMask))

        // Glisse X -> Y -> A -> LT : les 4 restent enfoncés simultanément.
        state.move(btn(GamepadButton.Y).center, zones)
        assertEquals(setOf(GamepadButton.X, GamepadButton.Y), heldButtons(state.heldMask))
        state.move(btn(GamepadButton.A).center, zones)
        assertEquals(setOf(GamepadButton.X, GamepadButton.Y, GamepadButton.A), heldButtons(state.heldMask))
        state.move(btn(GamepadButton.LT).center, zones)
        assertTrue(state.addedMask and slideBit(GamepadButton.LT) != 0)
        assertEquals(
            setOf(GamepadButton.X, GamepadButton.Y, GamepadButton.A, GamepadButton.LT),
            heldButtons(state.heldMask),
        )

        // Sortie complète du doigt : aucun bouton n'est relâché avant le UP.
        state.move(Offset(950f, 470f), zones)
        assertEquals(0, state.removedMask)
        assertEquals(4, heldButtons(state.heldMask).size)

        // Les 8 boutons sont dans le groupe et reconnus en géométrie circulaire à 85 %.
        val all = listOf(
            GamepadButton.X, GamepadButton.Y, GamepadButton.RB, GamepadButton.LB,
            GamepadButton.A, GamepadButton.B, GamepadButton.RT, GamepadButton.LT,
        )
        all.forEach { button ->
            val zone = btn(button)
            assertEquals(SlideGroup.ARCADE, slideGroupOf(zone, Device.ARCADE))
            assertEquals(SlideGroup.ARCADE, slideGroupOfArcade(zone))
            assertTrue(SlideChord.insideSlide(zone, zone.center))
            val far = zone.center + Offset(hypot(1f, 0f) * (zone.radius * 0.95f), 0f)
            assertFalse(SlideChord.insideSlide(zone, far))
        }

        // Deux pointeurs = deux états indépendants (relâchement propre par pointerId).
        val second = SlideChordState(SlideGroup.ARCADE, btn(GamepadButton.B))
        second.begin(zones)
        second.beginButton(GamepadButton.B)
        second.move(btn(GamepadButton.RB).center, zones)
        assertEquals(setOf(GamepadButton.B, GamepadButton.RB), heldButtons(second.heldMask))
        assertEquals(4, heldButtons(state.heldMask).size)
    }

    private fun heldButtons(mask: Int): Set<GamepadButton> =
        GamepadButton.entries.filter { slideBit(it) and mask != 0 }.toSet()
}
