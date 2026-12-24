package com.rrr.app.ui.control

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rrr.app.ui.control.gamepad.CometTrail
import com.rrr.app.ui.control.gamepad.ShockwavePool
import com.rrr.app.ui.control.gamepad.rememberRrrHaptics
import kotlin.math.abs

private val PadAccent = Color(0xFF3FD2FF)
private val PadBgTop = Color(0xFF131924)
private val PadBgBottom = Color(0xFF0C1018)
private val PadBorder = Color(0xFF35516B)
private val PadDot = Color(0xFF3A4B63)

/**
 * Multi-touch dotted trackpad supporting all 3 requested scroll gestures:
 * 1. Two-finger drag anywhere on the dotted area -> vertical & horizontal scrolling.
 * 2. One-finger drag on the graduated SCROLL rail on the right edge -> one-handed scrolling.
 * 3. Holding the center MIDDLE/SCROLL pill (`scrollModeHeld = true`) and dragging on the pad -> scrolling.
 *
 * Includes zero-allocation comet trail (12 pts / 240 ms) and shockwave + 90 ms core flash.
 */
@Composable
fun TouchpadSurface(
    modifier: Modifier = Modifier,
    showDots: Boolean = true,
    showCrosshair: Boolean = false,
    showScrollRail: Boolean = true,
    scrollRailWidth: Dp = 32.dp,
    scrollModeHeld: Boolean = false,
    cornerRadius: Dp = 14.dp,
    glowBorder: Boolean = false,
    onMove: (dx: Int, dy: Int) -> Unit,
    onLeftClick: () -> Unit,
    onRightClick: () -> Unit,
    onScroll: (steps: Int) -> Unit,
    onScrollHV: (vSteps: Int, hSteps: Int) -> Unit = { v, _ -> onScroll(v) },
    content: @Composable BoxScope.() -> Unit = {},
) {
    val latestMove = rememberUpdatedState(onMove)
    val latestLeftClick = rememberUpdatedState(onLeftClick)
    val latestRightClick = rememberUpdatedState(onRightClick)
    val latestScrollHV = rememberUpdatedState(onScrollHV)
    val latestScrollHeld = rememberUpdatedState(scrollModeHeld)
    val haptics = rememberRrrHaptics()
    val textMeasurer = rememberTextMeasurer()

    val comet = remember { CometTrail() }
    val shockwaves = remember { ShockwavePool() }
    val activePointers = remember { mutableStateMapOf<PointerId, Offset>() }

    var railActive by remember { mutableStateOf(false) }
    var railThumbFrac by remember { mutableFloatStateOf(0.5f) }
    var fxFrameTick by remember { mutableLongStateOf(0L) }
    var fxActive by remember { mutableStateOf(false) }

    // 60 fps frame driver — sleeps completely (0% CPU) when idle.
    LaunchedEffect(fxActive) {
        while (fxActive) {
            withFrameNanos {
                val now = SystemClock.uptimeMillis()
                fxFrameTick = now
                if (!comet.hasActive(now) && !shockwaves.hasActive(now)) {
                    fxActive = false
                }
            }
        }
    }

    val shape = RoundedCornerShape(cornerRadius)

    Box(
        modifier = modifier
            .clip(shape)
            .background(Brush.verticalGradient(listOf(PadBgTop, PadBgBottom)))
            .border(
                width = if (glowBorder || scrollModeHeld) 1.5.dp else 1.1.dp,
                color = when {
                    scrollModeHeld -> PadAccent.copy(alpha = 0.85f)
                    glowBorder -> PadAccent.copy(alpha = 0.60f)
                    else -> PadBorder
                },
                shape = shape,
            ),
    ) {
        Row(Modifier.fillMaxSize()) {
            // ── Main dotted multitouch area ──────────────────────────────────
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .pointerInput(Unit) {
                        val slop = viewConfiguration.touchSlop
                        val moveScale = 1.55f / density
                        val scrollStepPx = 22.dp.toPx()

                        awaitPointerEventScope {
                            while (true) {
                                // Gesture tracking starts instantaneously on first down.
                                var downPos = Offset.Zero
                                var maxPointers = 0
                                var moved = false
                                var rawTravel = 0f
                                var accumX = 0f
                                var accumY = 0f
                                var accumScrollV = 0f
                                var accumScrollH = 0f
                                var lastSinglePos = Offset.Zero
                                var lastCentroid: Offset? = null
                                val seenIds = mutableSetOf<PointerId>()

                                val firstEvent = awaitPointerEvent()
                                val initialPressed = firstEvent.changes.filter { it.pressed }
                                if (initialPressed.isEmpty()) continue
                                val primary = initialPressed.first()
                                downPos = primary.position
                                lastSinglePos = downPos
                                primary.consume()
                                val now0 = SystemClock.uptimeMillis()
                                shockwaves.spawn(downPos, 32f * density, PadAccent, now0)
                                comet.add(downPos, now0)
                                fxActive = true
                                fxFrameTick = now0

                                initialPressed.forEach {
                                    activePointers[it.id] = it.position
                                    seenIds.add(it.id)
                                }
                                maxPointers = initialPressed.size
                                if (initialPressed.size >= 2) {
                                    lastCentroid = centroidOf(initialPressed.map { it.position })
                                }

                                while (true) {
                                    val event = awaitPointerEvent()
                                    val pressed = event.changes.filter { it.pressed }
                                    val now = SystemClock.uptimeMillis()

                                    // Update live pointer halos
                                    val currentIds = pressed.map { it.id }.toSet()
                                    activePointers.keys.retainAll(currentIds)
                                    pressed.forEach {
                                        activePointers[it.id] = it.position
                                        seenIds.add(it.id)
                                    }
                                    if (pressed.isEmpty()) break
                                    if (pressed.size > maxPointers) maxPointers = pressed.size

                                    if (pressed.size >= 2) {
                                        // Gesture 1: Two-finger scroll (vertical + horizontal!)
                                        val c = centroidOf(pressed.map { it.position })
                                        lastCentroid?.let { prev ->
                                            val delta = c - prev
                                            rawTravel += delta.getDistance()
                                            if (rawTravel > slop) moved = true
                                            accumScrollV += delta.y
                                            accumScrollH += delta.x
                                            var sv = 0
                                            var sh = 0
                                            while (accumScrollV >= scrollStepPx) { sv -= 1; accumScrollV -= scrollStepPx }
                                            while (accumScrollV <= -scrollStepPx) { sv += 1; accumScrollV += scrollStepPx }
                                            while (accumScrollH >= scrollStepPx) { sh += 1; accumScrollH -= scrollStepPx }
                                            while (accumScrollH <= -scrollStepPx) { sh -= 1; accumScrollH += scrollStepPx }
                                            if (sv != 0 || sh != 0) {
                                                latestScrollHV.value(sv, sh)
                                                haptics.scrollDetent()
                                            }
                                            comet.add(c, now)
                                            fxActive = true
                                            fxFrameTick = now
                                        }
                                        lastCentroid = c
                                    } else {
                                        lastCentroid = null
                                        val p = pressed.first()
                                        val delta = p.position - lastSinglePos
                                        lastSinglePos = p.position
                                        rawTravel += delta.getDistance()
                                        if (!moved && rawTravel > slop) moved = true
                                        if (moved) {
                                            if (latestScrollHeld.value) {
                                                // Gesture 3: Holding central SCROLL pill + drag on pad = smooth scroll!
                                                accumScrollV += delta.y
                                                accumScrollH += delta.x
                                                var sv = 0
                                                var sh = 0
                                                while (accumScrollV >= scrollStepPx) { sv -= 1; accumScrollV -= scrollStepPx }
                                                while (accumScrollV <= -scrollStepPx) { sv += 1; accumScrollV += scrollStepPx }
                                                while (accumScrollH >= scrollStepPx) { sh += 1; accumScrollH -= scrollStepPx }
                                                while (accumScrollH <= -scrollStepPx) { sh -= 1; accumScrollH += scrollStepPx }
                                                if (sv != 0 || sh != 0) {
                                                    latestScrollHV.value(sv, sh)
                                                    haptics.scrollDetent()
                                                }
                                            } else {
                                                accumX += delta.x * moveScale
                                                accumY += delta.y * moveScale
                                                val dx = accumX.toInt()
                                                val dy = accumY.toInt()
                                                if (dx != 0 || dy != 0) {
                                                    accumX -= dx
                                                    accumY -= dy
                                                    latestMove.value(dx, dy)
                                                }
                                            }
                                            comet.add(p.position, now)
                                            fxActive = true
                                            fxFrameTick = now
                                        }
                                    }
                                    pressed.forEach { it.consume() }
                                }
                                activePointers.clear()

                                if (!moved) {
                                    val nowUp = SystemClock.uptimeMillis()
                                    if (maxPointers >= 2) {
                                        shockwaves.spawn(lastSinglePos, 40f * density, Color(0xFF9F7BFF), nowUp)
                                        haptics.buttonPress()
                                        latestRightClick.value()
                                    } else {
                                        shockwaves.spawn(lastSinglePos, 36f * density, PadAccent, nowUp)
                                        haptics.buttonPress()
                                        latestLeftClick.value()
                                    }
                                    fxActive = true
                                    fxFrameTick = nowUp
                                }
                            }
                        }
                    },
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val nowMs = fxFrameTick

                    // Subtle micro-dot grid
                    if (showDots) {
                        val step = 15.dp.toPx()
                        val dotR = 1.05.dp.toPx()
                        var y = step * 0.7f
                        var row = 0
                        while (y < size.height - 4.dp.toPx()) {
                            var x = step * 0.7f
                            while (x < size.width - 4.dp.toPx()) {
                                drawCircle(
                                    color = PadDot.copy(alpha = if (row % 2 == 0) 0.56f else 0.42f),
                                    radius = dotR,
                                    center = Offset(x, y),
                                )
                                x += step
                            }
                            y += step
                            row++
                        }
                    }

                    // Optional subtle center crosshair (Mouse screen Image 3!)
                    if (showCrosshair) {
                        val cx = size.width * 0.5f
                        val cy = size.height * 0.5f
                        val armW = (size.width * 0.14f).coerceAtMost(96.dp.toPx())
                        val armH = (size.height * 0.34f).coerceAtMost(64.dp.toPx())
                        drawLine(
                            brush = Brush.horizontalGradient(
                                colors = listOf(Color.Transparent, Color(0xFF5D7694).copy(alpha = 0.55f), Color.Transparent),
                                startX = cx - armW,
                                endX = cx + armW,
                            ),
                            start = Offset(cx - armW, cy),
                            end = Offset(cx + armW, cy),
                            strokeWidth = 1.1.dp.toPx(),
                        )
                        drawLine(
                            brush = Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color(0xFF5D7694).copy(alpha = 0.55f), Color.Transparent),
                                startY = cy - armH,
                                endY = cy + armH,
                            ),
                            start = Offset(cx, cy - armH),
                            end = Offset(cx, cy + armH),
                            strokeWidth = 1.1.dp.toPx(),
                        )
                    }

                    // Soft edge scroll mode glow indicator when center SCROLL pill is held
                    if (scrollModeHeld) {
                        drawRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(PadAccent.copy(alpha = 0.12f), Color.Transparent, PadAccent.copy(alpha = 0.12f)),
                            ),
                        )
                    }

                    // Finger halos
                    activePointers.values.forEach { pos ->
                        val r = 42.dp.toPx()
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(PadAccent.copy(alpha = 0.24f), Color.Transparent),
                                center = pos,
                                radius = r,
                            ),
                            radius = r,
                            center = pos,
                        )
                        drawCircle(Color.White.copy(alpha = 0.85f), 2.8.dp.toPx(), pos)
                    }

                    // Comet trail (12 pts max, 240 ms)
                    comet.draw(this, if (scrollModeHeld) Color(0xFF66F2D5) else PadAccent, maxStrokeWidth = 4.5.dp.toPx(), nowMs = nowMs)

                    // Shockwaves + 90 ms white core flash
                    shockwaves.draw(this, nowMs = nowMs)
                }
                content()
            }

            // ── Gesture 2: Right graduated one-handed SCROLL rail ────────────
            if (showScrollRail) {
                Box(
                    modifier = Modifier
                        .width(scrollRailWidth)
                        .fillMaxHeight()
                        .background(Color(0xFF0E131D))
                        .pointerInput(Unit) {
                            val scrollStepPx = 18.dp.toPx()
                            awaitPointerEventScope {
                                while (true) {
                                    var accum = 0f
                                    val firstEvent = awaitPointerEvent()
                                    val down = firstEvent.changes.firstOrNull { it.pressed } ?: continue
                                    railActive = true
                                    var lastY = down.position.y
                                    railThumbFrac = (down.position.y / size.height.coerceAtLeast(1)).coerceIn(0.12f, 0.88f)
                                    haptics.buttonPress()
                                    down.consume()

                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val p = event.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!p.pressed) break
                                        val dy = p.position.y - lastY
                                        lastY = p.position.y
                                        railThumbFrac = (p.position.y / size.height.coerceAtLeast(1)).coerceIn(0.12f, 0.88f)
                                        accum += dy
                                        var steps = 0
                                        while (accum >= scrollStepPx) { steps -= 1; accum -= scrollStepPx }
                                        while (accum <= -scrollStepPx) { steps += 1; accum += scrollStepPx }
                                        if (steps != 0) {
                                            latestScrollHV.value(steps, 0)
                                            haptics.scrollDetent()
                                        }
                                        p.consume()
                                    }
                                    railActive = false
                                }
                            }
                        },
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        // Left hairline divider
                        drawLine(
                            color = if (railActive) PadAccent.copy(alpha = 0.75f) else Color(0xFF283548),
                            start = Offset(0f, 0f),
                            end = Offset(0f, size.height),
                            strokeWidth = 1.dp.toPx(),
                        )

                        // Top & bottom chevron arrows
                        val cx = size.width * 0.5f
                        val chev = 4.dp.toPx()
                        val upY = 12.dp.toPx()
                        val downY = size.height - 12.dp.toPx()
                        val chevCol = if (railActive) PadAccent else Color(0xFF7D90A8)
                        drawPath(
                            Path().apply {
                                moveTo(cx - chev, upY + chev * 0.6f)
                                lineTo(cx, upY - chev * 0.5f)
                                lineTo(cx + chev, upY + chev * 0.6f)
                            },
                            chevCol,
                            style = Stroke(1.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )
                        drawPath(
                            Path().apply {
                                moveTo(cx - chev, downY - chev * 0.6f)
                                lineTo(cx, downY + chev * 0.5f)
                                lineTo(cx + chev, downY - chev * 0.6f)
                            },
                            chevCol,
                            style = Stroke(1.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )

                        // Fine horizontal tick marks
                        val top = 24.dp.toPx()
                        val bot = size.height - 24.dp.toPx()
                        val span = (bot - top).coerceAtLeast(10f)
                        val tickCount = ((span / 7.dp.toPx()).toInt()).coerceIn(6, 28)
                        for (i in 0..tickCount) {
                            val ty = top + span * (i.toFloat() / tickCount)
                            val major = i % 4 == 0
                            val halfW = if (major) size.width * 0.28f else size.width * 0.16f
                            drawLine(
                                color = Color(0xFF475B75).copy(alpha = if (major) 0.72f else 0.42f),
                                start = Offset(cx - halfW, ty),
                                end = Offset(cx + halfW, ty),
                                strokeWidth = 1.dp.toPx(),
                                cap = StrokeCap.Round,
                            )
                        }

                        // Glowing cyan active thumb pill indicator
                        val thumbY = top + span * railThumbFrac
                        val thumbH = if (railActive) 20.dp.toPx() else 12.dp.toPx()
                        val thumbW = if (railActive) size.width * 0.56f else size.width * 0.48f
                        drawRoundRect(
                            color = PadAccent.copy(alpha = if (railActive) 0.35f else 0.18f),
                            topLeft = Offset(cx - thumbW * 0.75f, thumbY - thumbH * 0.75f),
                            size = Size(thumbW * 1.5f, thumbH * 1.5f),
                            cornerRadius = CornerRadius(6.dp.toPx()),
                        )
                        drawRoundRect(
                            brush = Brush.horizontalGradient(listOf(PadAccent.copy(alpha = 0.7f), Color.White, PadAccent.copy(alpha = 0.7f))),
                            topLeft = Offset(cx - thumbW * 0.5f, thumbY - 1.6.dp.toPx()),
                            size = Size(thumbW, 3.2.dp.toPx()),
                            cornerRadius = CornerRadius(2.dp.toPx()),
                        )

                        // Tiny subtle side cue label on tall rails
                        if (size.height > 120.dp.toPx()) {
                            val labelRes = textMeasurer.measure(
                                text = "SCROLL",
                                style = TextStyle(color = Color(0xFF6B7F98), fontSize = 5.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.8.sp),
                            )
                            drawText(labelRes, topLeft = Offset((size.width - labelRes.size.width) * 0.5f, size.height - 22.dp.toPx() - labelRes.size.height))
                        }
                    }
                }
            }
        }
    }
}

private fun centroidOf(points: List<Offset>): Offset {
    var sx = 0f
    var sy = 0f
    for (p in points) { sx += p.x; sy += p.y }
    return Offset(sx / points.size, sy / points.size)
}
