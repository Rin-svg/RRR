package com.rrr.app.ui

/**
 * Fenêtre glissante bornée pour calculer p50 et p95 d'une durée (en ms ou µs),
 * sans aucune donnée saisie ni secret (§12.1).
 */
class LatencyStats(
    private val capacity: Int = DEFAULT_CAPACITY,
) {
    private val lock = Any()
    private val samples = DoubleArray(capacity)
    private var count = 0
    private var index = 0

    fun record(valueMs: Double) {
        if (!valueMs.isFinite() || valueMs < 0.0) return
        synchronized(lock) {
            samples[index] = valueMs
            index = (index + 1) % capacity
            if (count < capacity) count++
        }
    }

    fun snapshot(): Snapshot = synchronized(lock) {
        if (count == 0) return Snapshot(count = 0, p50Ms = null, p95Ms = null)
        val sorted = samples.copyOf(count).also { it.sort() }
        Snapshot(
            count = count,
            p50Ms = percentile(sorted, 0.50),
            p95Ms = percentile(sorted, 0.95),
        )
    }

    data class Snapshot(
        val count: Int = 0,
        val p50Ms: Double? = null,
        val p95Ms: Double? = null,
    )

    companion object {
        const val DEFAULT_CAPACITY = 256

        private fun percentile(sorted: DoubleArray, p: Double): Double {
            if (sorted.isEmpty()) return 0.0
            val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.size - 1)
            return sorted[idx]
        }
    }
}
