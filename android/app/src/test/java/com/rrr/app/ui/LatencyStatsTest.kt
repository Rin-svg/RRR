package com.rrr.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LatencyStatsTest {
    @Test
    fun computesP50AndP95AndStaysBounded() {
        val stats = LatencyStats(capacity = 100)
        assertNull(stats.snapshot().p50Ms)

        for (i in 1..100) {
            stats.record(i.toDouble())
        }
        val snap = stats.snapshot()
        assertEquals(100, snap.count)
        assertNotNull(snap.p50Ms)
        assertNotNull(snap.p95Ms)
        assertEquals(50.0, snap.p50Ms!!, 1.0)
        assertEquals(95.0, snap.p95Ms!!, 1.0)

        // Dépassement de la capacité : reste borné à 100.
        repeat(50) { stats.record(10.0) }
        assertEquals(100, stats.snapshot().count)
    }
}
