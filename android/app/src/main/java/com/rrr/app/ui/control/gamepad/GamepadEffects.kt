package com.rrr.app.ui.control.gamepad

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback

// ─────────────────────────────────────────────────────────────────────────────
// Multi-level haptics tuned for Android 13 Go / Tecno Pop 8 & premium hardware
// ─────────────────────────────────────────────────────────────────────────────

@Stable
class RrrHaptics(
    context: Context,
    private val composeHaptic: HapticFeedback,
) {
    private val vibrator: Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }.getOrNull()

    private val hasAmplitude: Boolean = runCatching {
        vibrator?.hasAmplitudeControl() == true
    }.getOrDefault(false)

    private var lastTriggerVibeMs = 0L

    /** Crisp mechanical press click (TextHandleMove only, avoids double Vibrator IPC on Go devices). */
    fun buttonPress() {
        composeHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    /** Lighter release tick mimicking a mechanical switch spring rebound. */
    fun buttonRelease() {
        pulseOneShot(durationMs = 6L, amplitude = 48)
    }

    /** Medium shoulder bump (LB/RB/L1/R1) — distinct from the light face-button click. */
    fun shoulderPress() {
        pulseOneShot(durationMs = 10L, amplitude = 120)
    }

    /** Firm confirmation when a trigger latches at full pull by sliding (LT/RT/L2/R2). */
    fun triggerSlideHit() {
        composeHaptic.performHapticFeedback(HapticFeedbackType.LongPress)
        pulseOneShot(durationMs = 18L, amplitude = 230)
    }

    /** Subtle tick when thumb leaves the stick deadzone (0.08f). */
    fun stickDeadzoneExit() {
        pulseOneShot(durationMs = 6L, amplitude = 56)
    }

    /** Firmer detent when stick reaches the outer ring (0.98f). */
    fun stickEdgeHit() {
        composeHaptic.performHapticFeedback(HapticFeedbackType.LongPress)
        pulseOneShot(durationMs = 16L, amplitude = 185)
    }

    /**
     * Progressive vibration ramp for analog triggers (L2/R2, LT/RT).
     * Maps progress 0f..1f to amplitude 1..255 with automatic short-pulse fallback
     * on devices where hasAmplitudeControl() is false.
     */
    fun triggerRamp(progress: Float) {
        val now = SystemClock.uptimeMillis()
        val p = progress.coerceIn(0f, 1f)
        if (p <= 0.05f) return
        val minIntervalMs = if (p >= 0.98f) 55L else 42L
        if (now - lastTriggerVibeMs < minIntervalMs) return
        lastTriggerVibeMs = now

        val amp = (1 + (p * 254f).toInt()).coerceIn(1, 255)
        val dur = if (p >= 0.98f) 18L else (6L + (p * 8f).toLong())
        pulseOneShot(durationMs = dur, amplitude = amp)
    }

    /** Scroll wheel / trackpad detent tick. */
    fun scrollDetent() {
        pulseOneShot(durationMs = 5L, amplitude = 40)
    }

    /** Synchronized force-feedback rumble hook for incoming UDP game vibration events. */
    fun playRumble(strength: Float, durationMs: Long = 55L) {
        val s = strength.coerceIn(0f, 1f)
        if (s <= 0.01f) return
        pulseOneShot(durationMs = durationMs.coerceIn(8L, 400L), amplitude = (s * 255f).toInt().coerceIn(1, 255))
    }

    private fun pulseOneShot(durationMs: Long, amplitude: Int) {
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return
        runCatching {
            val effect = if (hasAmplitude) {
                VibrationEffect.createOneShot(durationMs, amplitude.coerceIn(1, 255))
            } else {
                // Automatic short-pulse fallback when amplitude control is unavailable.
                val fallbackMs = if (amplitude < 90) 6L else durationMs.coerceAtMost(18L)
                VibrationEffect.createOneShot(fallbackMs, VibrationEffect.DEFAULT_AMPLITUDE)
            }
            vib.vibrate(effect)
        }
    }
}

@Composable
fun rememberRrrHaptics(): RrrHaptics {
    val context = LocalContext.current.applicationContext
    val composeHaptic = LocalHapticFeedback.current
    return remember(context, composeHaptic) { RrrHaptics(context, composeHaptic) }
}

// ─────────────────────────────────────────────────────────────────────────────
// Zero-allocation shockwave ring + 90ms instant core flash pool
// ─────────────────────────────────────────────────────────────────────────────

class ShockwavePool(private val capacity: Int = MAX_WAVES) {
    private val active = BooleanArray(capacity)
    private val startMs = LongArray(capacity)
    private val x = FloatArray(capacity)
    private val y = FloatArray(capacity)
    private val baseRadius = FloatArray(capacity)
    private val color = Array(capacity) { Color.Cyan }
    private var cursor = 0

    fun spawn(pos: Offset, radius: Float, accent: Color, nowMs: Long = SystemClock.uptimeMillis()) {
        val idx = cursor
        cursor = (cursor + 1) % capacity
        active[idx] = true
        startMs[idx] = nowMs
        x[idx] = pos.x
        y[idx] = pos.y
        baseRadius[idx] = radius.coerceAtLeast(14f)
        color[idx] = accent
    }

    fun hasActive(nowMs: Long = SystemClock.uptimeMillis()): Boolean {
        for (i in 0 until capacity) {
            if (active[i] && nowMs - startMs[i] < WAVE_DURATION_MS) return true
        }
        return false
    }

    fun draw(scope: DrawScope, nowMs: Long = SystemClock.uptimeMillis()) {
        for (i in 0 until capacity) {
            if (!active[i]) continue
            val elapsed = nowMs - startMs[i]
            if (elapsed >= WAVE_DURATION_MS || elapsed < 0L) {
                active[i] = false
                continue
            }

            val rawT = elapsed.toFloat() / WAVE_DURATION_MS.toFloat()
            val eased = FastOutSlowInEasing.transform(rawT)
            val center = Offset(x[i], y[i])
            val col = color[i]

            // 1. Tight targeted ripple ring hugging the pressed control (0.62x -> 1.18x, no messy overflow)
            val ringRadius = baseRadius[i] * (0.62f + 0.56f * eased)
            val ringAlpha = (1f - eased) * 0.68f
            scope.drawCircle(
                color = col.copy(alpha = ringAlpha * 0.28f),
                radius = ringRadius,
                center = center,
                style = Stroke(width = 5.5f * (1f - eased * 0.55f)),
            )
            scope.drawCircle(
                color = lerpColor(Color.White, col, eased).copy(alpha = ringAlpha),
                radius = ringRadius,
                center = center,
                style = Stroke(width = 2.0f * (1f - eased * 0.45f)),
            )
            // Subtle crisp inner echo ring staying inside the control rim
            val innerRadius = baseRadius[i] * (0.42f + 0.52f * eased)
            scope.drawCircle(
                color = Color.White.copy(alpha = ringAlpha * 0.35f),
                radius = innerRadius,
                center = center,
                style = Stroke(width = 1.2f),
            )

            // 2. Instant core flash (0 -> 75 ms) strictly contained inside the button face
            if (elapsed < FLASH_DURATION_MS) {
                val ft = elapsed.toFloat() / FLASH_DURATION_MS.toFloat()
                val flashAlpha = (1f - ft) * 0.72f
                val flashColor = lerpColor(Color.White, col, ft * 0.65f)
                scope.drawCircle(
                    color = flashColor.copy(alpha = flashAlpha * 0.38f),
                    radius = baseRadius[i] * (0.60f + ft * 0.22f),
                    center = center,
                )
                scope.drawCircle(
                    color = Color.White.copy(alpha = flashAlpha * 0.65f),
                    radius = baseRadius[i] * (0.28f + ft * 0.14f),
                    center = center,
                )
            }
        }
    }

    companion object {
        const val MAX_WAVES = 12
        const val WAVE_DURATION_MS = 190L
        const val FLASH_DURATION_MS = 75L
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Zero-allocation bounded comet trail (12 points max, 240 ms lifetime)
// ─────────────────────────────────────────────────────────────────────────────

class CometTrail(private val maxPoints: Int = MAX_POINTS) {
    private val xs = FloatArray(maxPoints)
    private val ys = FloatArray(maxPoints)
    private val times = LongArray(maxPoints)
    private var head = 0 // next write slot
    private var count = 0

    fun add(pos: Offset, nowMs: Long = SystemClock.uptimeMillis()) {
        xs[head] = pos.x
        ys[head] = pos.y
        times[head] = nowMs
        head = (head + 1) % maxPoints
        if (count < maxPoints) count++
    }

    fun clear() {
        count = 0
        head = 0
    }

    fun hasActive(nowMs: Long = SystemClock.uptimeMillis()): Boolean {
        if (count == 0) return false
        val newestIdx = (head - 1 + maxPoints) % maxPoints
        return nowMs - times[newestIdx] < LIFETIME_MS
    }

    fun draw(
        scope: DrawScope,
        accent: Color,
        maxStrokeWidth: Float = 8f,
        nowMs: Long = SystemClock.uptimeMillis(),
    ) {
        if (count < 2) return
        val oldestIdx = (head - count + maxPoints) % maxPoints
        var prevX = 0f
        var prevY = 0f
        var prevLife = 0f
        var hasPrev = false

        for (step in 0 until count) {
            val idx = (oldestIdx + step) % maxPoints
            val age = nowMs - times[idx]
            if (age >= LIFETIME_MS || age < 0L) {
                hasPrev = false
                continue
            }
            val life = 1f - (age.toFloat() / LIFETIME_MS.toFloat())
            val cx = xs[idx]
            val cy = ys[idx]
            if (hasPrev) {
                val segLife = ((prevLife + life) * 0.5f).coerceIn(0f, 1f)
                val segAlpha = segLife * segLife
                // Soft outer ribbon glow
                scope.drawLine(
                    color = accent.copy(alpha = segAlpha * 0.36f),
                    start = Offset(prevX, prevY),
                    end = Offset(cx, cy),
                    strokeWidth = (maxStrokeWidth * 1.9f * segLife).coerceAtLeast(1.5f),
                    cap = StrokeCap.Round,
                )
                // Crisp tapered bright core
                scope.drawLine(
                    color = lerpColor(accent, Color.White, segLife * 0.55f).copy(alpha = segAlpha * 0.90f),
                    start = Offset(prevX, prevY),
                    end = Offset(cx, cy),
                    strokeWidth = (maxStrokeWidth * 0.65f * segLife).coerceAtLeast(1f),
                    cap = StrokeCap.Round,
                )
            }
            prevX = cx
            prevY = cy
            prevLife = life
            hasPrev = true
        }
    }

    companion object {
        const val MAX_POINTS = 12
        const val LIFETIME_MS = 240L
    }
}
