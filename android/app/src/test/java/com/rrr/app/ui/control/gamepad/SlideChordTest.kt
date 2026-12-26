package com.rrr.app.ui.control.gamepad

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.rrr.app.emulation.GamepadButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/**
 * Logique pure du glissé multi-boutons cumulatif (slide-chord) : cumul face/menu,
 * latch trigger plein par glissé, remplacement D-pad à 8 secteurs, deux doigts
 * indépendants, ancrage souple du stick et résolution de claim à priorité max.
 */
class SlideChordTest {

    private val viewport = GamepadViewport.compute(widthPx = 2400f, heightPx = 1080f, safeLeftPx = 0f, safeRightPx = 0f)
    private val xboxZones = buildXboxHitZones(viewport)
    private val psZones = buildPlayStationHitZones(viewport, isPs5 = false)

    private fun faceZone(button: GamepadButton): HitZone.Button =
        xboxZones.filterIsInstance<HitZone.Button>().first { it.button == button }

    private fun buttonsOf(mask: Int): Set<GamepadButton> {
        val out = mutableSetOf<GamepadButton>()
        var m = mask
        while (m != 0) {
            val bit = m and -m
            out += GamepadButton.entries[Integer.numberOfTrailingZeros(bit)]
            m = m xor bit
        }
        return out
    }

    /** Échantillonne la ligne droite de [from] à [to] et applique move() à chaque pas. */
    fun slide(state: SlideChordState, from: Offset, to: Offset, steps: Int = 12) {
        for (i in 1..steps) {
            val t = i.toFloat() / steps
            state.move(Offset(from.x + (to.x - from.x) * t, from.y + (to.y - from.y) * t), xboxZones)
        }
    }

    // ── Boutons ronds : cumul jusqu'au up ──────────────────────────────────────

    @Test
    fun slideFromXToAdjacentAKeepsBothHeld() {
        val x = faceZone(GamepadButton.X)
        val a = faceZone(GamepadButton.A)
        val state = SlideChordState(SlideGroup.FACE, x)
        state.begin(xboxZones)
        state.beginButton(GamepadButton.X)

        slide(state, x.center, a.center)

        val held = buttonsOf(state.heldMask)
        assertTrue("X doit rester tenu (cumul)", GamepadButton.X in held)
        assertTrue("A doit s'ajouter à l'arrivée", GamepadButton.A in held)
        assertFalse("Y ne doit pas être accroché en traversant", GamepadButton.Y in held)
        assertFalse("B ne doit pas être accroché en traversant", GamepadButton.B in held)
    }

    @Test
    fun slideAcrossCenterToOppositeBSkipsPerpendicularButtons() {
        val x = faceZone(GamepadButton.X)
        val b = faceZone(GamepadButton.B)
        val state = SlideChordState(SlideGroup.FACE, x)
        state.begin(xboxZones)
        state.beginButton(GamepadButton.X)

        slide(state, x.center, b.center, steps = 20)

        val held = buttonsOf(state.heldMask)
        assertTrue("X doit rester tenu", GamepadButton.X in held)
        assertTrue("B doit s'ajouter en traversant le centre", GamepadButton.B in held)
        assertFalse("Y (perpendiculaire) ne doit jamais s'ajouter", GamepadButton.Y in held)
        assertFalse("A (perpendiculaire) ne doit jamais s'ajouter", GamepadButton.A in held)
    }

    @Test
    fun buttonOutsideThresholdIsNotAddedBySlide() {
        val x = faceZone(GamepadButton.X)
        val a = faceZone(GamepadButton.A)
        // Point sur le rayon mais hors seuil 85 % : ni A ni Y ajoutés.
        val justOutsideA = Offset(
            a.center.x - (a.radius * 0.95f),
            a.center.y - (a.radius * 0.95f),
        )
        val distToA = hypot(justOutsideA.x - a.center.x, justOutsideA.y - a.center.y)
        assertTrue("le point doit rester hors du disque 85 %", distToA > a.radius * SLIDE_THRESHOLD)

        val state = SlideChordState(SlideGroup.FACE, x)
        state.begin(xboxZones)
        state.beginButton(GamepadButton.X)
        state.move(justOutsideA, xboxZones)

        assertEquals(setOf(GamepadButton.X), buttonsOf(state.heldMask))
    }

    // ── Épaules : bumper cumulé + trigger latché plein ─────────────────────────

    @Test
    fun slideFromRbToRtLatchesFullTriggerWhileRbStaysHeld() {
        val rb = xboxZones.filterIsInstance<HitZone.RectButton>().first { it.button == GamepadButton.RB }
        val rt = xboxZones.filterIsInstance<HitZone.Trigger>().first { !it.isLeft }
        val state = SlideChordState(SlideGroup.SHOULDER_RIGHT, rb)
        state.begin(xboxZones)
        state.beginButton(GamepadButton.RB)
        assertEquals(0f, state.triggerValue, 0f)

        state.move(rt.rect.center, xboxZones)

        val held = buttonsOf(state.heldMask)
        assertTrue("RB doit rester tenu", GamepadButton.RB in held)
        assertTrue("RT doit être latché à fond", state.triggerEntered)
        assertEquals(1f, state.triggerValue, 0f)
    }

    @Test
    fun slideFromL1ToL2LatchesFullTriggerWhileL1StaysHeld() {
        val l1 = psZones.filterIsInstance<HitZone.RectButton>().first { it.button == GamepadButton.LB }
        val l2 = psZones.filterIsInstance<HitZone.Trigger>().first { it.isLeft }
        val state = SlideChordState(SlideGroup.SHOULDER_LEFT, l1)
        state.begin(psZones)
        state.beginButton(GamepadButton.LB)

        state.move(l2.rect.center, psZones)

        val held = buttonsOf(state.heldMask)
        assertTrue("L1 doit rester tenu", GamepadButton.LB in held)
        assertEquals(1f, state.triggerValue, 0f)
        assertTrue(state.triggerEntered)
    }

    @Test
    fun triggerReturnsToZeroWhenLeavingRectAndReLatchesOnReentry() {
        val rt = xboxZones.filterIsInstance<HitZone.Trigger>().first { !it.isLeft }
        val rb = xboxZones.filterIsInstance<HitZone.RectButton>().first { it.button == GamepadButton.RB }
        val state = SlideChordState(SlideGroup.SHOULDER_RIGHT, rb)
        state.begin(xboxZones)
        state.beginButton(GamepadButton.RB)

        state.move(rt.rect.center, xboxZones)
        assertEquals(1f, state.triggerValue, 0f)

        state.move(rb.rect.center, xboxZones) // sortie du rect trigger
        assertEquals("sortie du rect → 0", 0f, state.triggerValue, 0f)
        assertTrue(state.triggerExited)
        assertTrue("RB reste tenu (cumul)", GamepadButton.RB in buttonsOf(state.heldMask))

        state.move(rt.rect.center, xboxZones) // réentrée par glisse → 1.0 forcée
        assertEquals(1f, state.triggerValue, 0f)
        assertTrue(state.triggerEntered)
    }

    // ── D-pad : 8 secteurs, remplacement du set ────────────────────────────────

    @Test
    fun dpadSectorMaskCoversEightCardinalAndDiagonalSectors() {
        val dpad = HitZone.Dpad(center = Offset(100f, 100f), outerRadius = 50f, deadRadius = 10f)
        val up = slideBit(GamepadButton.DPAD_UP)
        val down = slideBit(GamepadButton.DPAD_DOWN)
        val left = slideBit(GamepadButton.DPAD_LEFT)
        val right = slideBit(GamepadButton.DPAD_RIGHT)

        assertEquals(right, SlideChord.sectorMask(Offset(150f, 100f), dpad))                // E
        assertEquals(right or down, SlideChord.sectorMask(Offset(135f, 135f), dpad))         // SE
        assertEquals(down, SlideChord.sectorMask(Offset(100f, 150f), dpad))                 // S
        assertEquals(down or left, SlideChord.sectorMask(Offset(65f, 135f), dpad))           // SW
        assertEquals(left, SlideChord.sectorMask(Offset(50f, 100f), dpad))                   // W
        assertEquals(left or up, SlideChord.sectorMask(Offset(65f, 65f), dpad))              // NW
        assertEquals(up, SlideChord.sectorMask(Offset(100f, 50f), dpad))                     // N
        assertEquals(up or right, SlideChord.sectorMask(Offset(135f, 65f), dpad))            // NE
    }

    @Test
    fun dpadSectorMaskIsEmptyOutsideCircleAndInDeadRadius() {
        val dpad = HitZone.Dpad(center = Offset(100f, 100f), outerRadius = 50f, deadRadius = 10f)
        assertEquals(0, SlideChord.sectorMask(Offset(160f, 100f), dpad))
        assertEquals(0, SlideChord.sectorMask(Offset(105f, 100f), dpad))
    }

    @Test
    fun dpadSlideReplacesPreviousDirectionSet() {
        val dpad = xboxZones.filterIsInstance<HitZone.Dpad>().first()
        val state = SlideChordState(SlideGroup.DPAD, dpad)
        state.begin(xboxZones)

        val north = Offset(dpad.center.x, dpad.center.y - dpad.outerRadius * 0.7f)
        state.beginDpad(SlideChord.sectorMask(north, dpad))
        assertEquals(setOf(GamepadButton.DPAD_UP), buttonsOf(state.heldMask))

        // Glissement vers la droite : UP retiré, RIGHT ajouté.
        val east = Offset(dpad.center.x + dpad.outerRadius * 0.7f, dpad.center.y)
        state.move(east, xboxZones)

        assertEquals(setOf(GamepadButton.DPAD_RIGHT), buttonsOf(state.heldMask))
        assertEquals(slideBit(GamepadButton.DPAD_RIGHT), state.addedMask)
        assertEquals(slideBit(GamepadButton.DPAD_UP), state.removedMask)

        // Hors du cercle : set vide.
        state.move(Offset(dpad.center.x + dpad.outerRadius * 1.5f, dpad.center.y), xboxZones)
        assertEquals(0, state.heldMask)
        assertEquals(slideBit(GamepadButton.DPAD_RIGHT), state.removedMask)
    }

    // ── Deux doigts indépendants ───────────────────────────────────────────────

    @Test
    fun twoFingersOnFaceClusterKeepIndependentMasks() {
        val x = faceZone(GamepadButton.X)
        val a = faceZone(GamepadButton.A)

        val finger1 = SlideChordState(SlideGroup.FACE, x)
        finger1.begin(xboxZones)
        finger1.beginButton(GamepadButton.X)

        val finger2 = SlideChordState(SlideGroup.FACE, a)
        finger2.begin(xboxZones)
        finger2.beginButton(GamepadButton.A)

        // Le premier doigt glisse vers B, le second reste sur A.
        slide(finger1, x.center, faceZone(GamepadButton.B).center)

        assertEquals(setOf(GamepadButton.X, GamepadButton.B), buttonsOf(finger1.heldMask))
        assertEquals(setOf(GamepadButton.A), buttonsOf(finger2.heldMask))
        // Relâcher le doigt 2 n'affecte pas le doigt 1 (masques disjoints).
        finger2.move(Offset(-9999f, -9999f), xboxZones) // hors de tout : A reste tenu (cumul)
        assertEquals(setOf(GamepadButton.A), buttonsOf(finger2.heldMask))
        assertEquals(setOf(GamepadButton.X, GamepadButton.B), buttonsOf(finger1.heldMask))
    }

    // ── Claim : priorité max + marge des zones de groupe ───────────────────────

    @Test
    fun claimZonePrefersHighestPriorityOnOverlap() {
        // Un point dans le chevauchement stick/dpad doit donner le stick (17 > 15).
        val stick = xboxZones.filterIsInstance<HitZone.Stick>().first { it.isLeft }
        val dpad = xboxZones.filterIsInstance<HitZone.Dpad>().first()
        val overlap = Offset(dpad.center.x - dpad.outerRadius + 2f, dpad.center.y - 10f)
        val onStick = hypot(overlap.x - stick.center.x, overlap.y - stick.center.y) <= stick.radius
        if (onStick) {
            assertEquals(stick, SlideChord.claimZone(xboxZones, overlap, 0f))
        }

        // Priorité pure : le dock (25) gagne sur le stick (17) quand les deux contiennent le point.
        val dock = xboxZones.filterIsInstance<HitZone.OpenKeyboard>().first()
        val inDock = dock.rect.center
        val claimed = SlideChord.claimZone(xboxZones, inDock, 0f)
        assertNotNull(claimed)
        assertTrue(claimed is HitZone.OpenKeyboard)
    }

    @Test
    fun claimZoneGroupMarginExpandsFaceButtonsOnly() {
        val a = faceZone(GamepadButton.A)
        // 3 unités hors du rayon (à droite de A, zone dégagée) : hors claim sans marge,
        // dedans avec la marge de groupe (4 dp).
        val justOutside = Offset(a.center.x + a.radius + 3f, a.center.y)
        assertEquals(null, SlideChord.claimZone(xboxZones, justOutside, 0f))
        assertEquals(a, SlideChord.claimZone(xboxZones, justOutside, 4f))
        // La marge ne touche pas aux zones non-groupe : le dock n'est pas élargi.
        val dock = xboxZones.filterIsInstance<HitZone.OpenKeyboard>().first()
        val outsideDock = Offset(dock.rect.center.x, dock.rect.bottom + 2f)
        assertEquals(null, SlideChord.claimZone(xboxZones, outsideDock, 4f))
    }

    @Test
    fun slideGroupMappingRoutesZonesToTheirGroup() {
        assertEquals(SlideGroup.FACE, slideGroupOf(faceZone(GamepadButton.A)))
        assertEquals(
            SlideGroup.MENU,
            slideGroupOf(xboxZones.filterIsInstance<HitZone.Button>().first { it.button == GamepadButton.BACK }),
        )
        assertEquals(
            SlideGroup.SHOULDER_LEFT,
            slideGroupOf(xboxZones.filterIsInstance<HitZone.Trigger>().first { it.isLeft }),
        )
        assertEquals(
            SlideGroup.SHOULDER_RIGHT,
            slideGroupOf(xboxZones.filterIsInstance<HitZone.RectButton>().first { it.button == GamepadButton.RB }),
        )
        assertEquals(SlideGroup.DPAD, slideGroupOf(xboxZones.filterIsInstance<HitZone.Dpad>().first()))
        // LS / GUIDE / touchpad gardent le chemin simple (Btn).
        assertEquals(
            null,
            slideGroupOf(xboxZones.filterIsInstance<HitZone.RectButton>().first { it.button == GamepadButton.LS }),
        )
        assertEquals(
            null,
            slideGroupOf(xboxZones.filterIsInstance<HitZone.Button>().first { it.button == GamepadButton.GUIDE }),
        )
    }

    // ── Stick : ancrage souple borné à 18.dp ───────────────────────────────────

    @Test
    fun softStickAnchorIsClampedToMaxOffset() {
        val center = Offset(500f, 300f)
        val maxOffset = 18f

        // Premier contact loin du centre : l'ancrage est borné à 18 unités.
        val far = Offset(500f + 120f, 300f)
        val anchorFar = SlideChord.softStickAnchor(far, center, maxOffset)
        assertEquals(18f, hypot(anchorFar.x - center.x, anchorFar.y - center.y), 0.001f)

        // Premier contact proche : l'ancrage rejoint exactement le contact (décalage ≤ 18).
        val near = Offset(500f + 9f, 300f + 9f)
        val anchorNear = SlideChord.softStickAnchor(near, center, maxOffset)
        assertEquals(near, anchorNear)
        assertTrue(hypot(anchorNear.x - center.x, anchorNear.y - center.y) <= maxOffset)

        // Décalage dans la direction du contact, jamais opposé.
        assertTrue(anchorFar.x > center.x)
        assertEquals(300f, anchorFar.y, 0.001f)
    }

    @Test
    fun softStickAnchorNeverExceedsLimitAlongAnyDirection() {
        val center = Offset(0f, 0f)
        val maxOffset = 18f
        val samples = listOf(
            Offset(1000f, 0f), Offset(-1000f, 0f), Offset(0f, 1000f), Offset(0f, -1000f),
            Offset(640f, 360f), Offset(-640f, -360f), Offset(640f, -360f), Offset(-640f, 360f),
        )
        for (first in samples) {
            val anchor = SlideChord.softStickAnchor(first, center, maxOffset)
            val dist = hypot(anchor.x - center.x, anchor.y - center.y)
            assertTrue("décalage $dist > $maxOffset pour contact $first", dist <= maxOffset + 0.001f)
        }
    }
}
