package com.rrr.app.ui.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Suivi souris 1:1 : delta = position - previousPosition du même pointerId,
 * première frame = 0 et réinitialisation propre du scroll 2 doigts vers 1 doigt.
 */
class TrackpadMouseDeltaTest {

    @Test
    fun firstContactFrameIsZeroAndFollowingFramesUseSamePointerDelta() {
        val tracker = TrackpadMouseDeltaTracker()
        val out = FloatArray(2)

        // Frame de contact (down) : ancrage, aucun déplacement émis.
        assertFalse(tracker.onSinglePointer("doigt-1", 100f, 200f, 0f, 0f, out))
        assertEquals(0f, out[0], 0f)
        assertEquals(0f, out[1], 0f)
        // Frame suivante sans mouvement : delta exact 0.
        assertTrue(tracker.onSinglePointer("doigt-1", 100f, 200f, 100f, 200f, out))
        assertEquals(0f, out[0], 0f)
        assertEquals(0f, out[1], 0f)

        // Frame suivante : variation exacte entre position et previousPosition.
        assertTrue(tracker.onSinglePointer("doigt-1", 106f, 197f, 100f, 200f, out))
        assertEquals(6f, out[0], 0f)
        assertEquals(-3f, out[1], 0f)

        // L'accumulation de plusieurs frames est exactement le déplacement du doigt.
        assertTrue(tracker.onSinglePointer("doigt-1", 110f, 205f, 106f, 197f, out))
        assertEquals(4f, out[0], 0f)
        assertEquals(8f, out[1], 0f)
    }

    @Test
    fun multiTouchScrollTransitionBackToSingleFingerNeverJumps() {
        val tracker = TrackpadMouseDeltaTracker()
        val out = FloatArray(2)

        tracker.anchor("doigt-1")
        assertTrue(tracker.onSinglePointer("doigt-1", 20f, 20f, 15f, 18f, out))

        // Passage à 2 doigts (scroll) : reset explicite.
        tracker.reset()
        assertFalse(tracker.onSinglePointer("doigt-1", 300f, 300f, 20f, 20f, out))
        assertEquals(0f, out[0], 0f)
        assertEquals(0f, out[1], 0f)

        // Le doigt restant reprend : première frame = 0 même si sa position a bondi.
        assertFalse(tracker.onSinglePointer("doigt-2", 260f, 280f, 120f, 140f, out))
        assertEquals(0f, out[0], 0f)
        assertEquals(0f, out[1], 0f)

        // Puis le suivi reprend proprement avec le nouveau pointerId.
        assertTrue(tracker.onSinglePointer("doigt-2", 257f, 275f, 260f, 280f, out))
        assertEquals(-3f, out[0], 0f)
        assertEquals(-5f, out[1], 0f)
    }

    @Test
    fun pointerIdChangeResetsAnchorInsteadOfReusingAnotherFingerPosition() {
        val tracker = TrackpadMouseDeltaTracker()
        val out = FloatArray(2)

        tracker.anchor(1)
        assertTrue(tracker.onSinglePointer(1, 50f, 50f, 40f, 40f, out))
        assertEquals(10f, out[0], 0f)
        assertEquals(10f, out[1], 0f)

        // Nouveau doigt sans reset manuel : aucun saut, delta 0 et nouvel ancrage.
        assertFalse(tracker.onSinglePointer(2, 400f, 300f, 50f, 50f, out))
        assertEquals(0f, out[0], 0f)
        assertEquals(0f, out[1], 0f)

        assertTrue(tracker.onSinglePointer(2, 401f, 299f, 400f, 300f, out))
        assertEquals(1f, out[0], 0f)
        assertEquals(-1f, out[1], 0f)
    }
}
