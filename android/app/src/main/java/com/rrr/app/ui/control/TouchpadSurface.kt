package com.rrr.app.ui.control

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.hypot

private val PadAccent = Color(0xFF3FD2FF)
private val PadBgTop = Color(0xFF131924)
private val PadBgBottom = Color(0xFF0C1018)
private val PadBorder = Color(0xFF35516B)
private val PadDot = Color(0xFF3A4B63)
private val PadDotEven = PadDot.copy(alpha = 0.56f)
private val PadDotOdd = PadDot.copy(alpha = 0.42f)
private val PadCrosshairColor = Color(0xFF5D7694).copy(alpha = 0.55f)
private val PadScrollGlowColor = PadAccent.copy(alpha = 0.12f)
private val PadRailDividerIdle = Color(0xFF283548)
private val PadRailDividerActive = PadAccent.copy(alpha = 0.75f)
private val PadRailChevronIdle = Color(0xFF7D90A8)
private val PadRailTickMajor = Color(0xFF475B75).copy(alpha = 0.72f)
private val PadRailTickMinor = Color(0xFF475B75).copy(alpha = 0.42f)
private val PadRailThumbHaloIdle = PadAccent.copy(alpha = 0.18f)
private val PadRailThumbHaloActive = PadAccent.copy(alpha = 0.35f)
private val PadScrollLabelStyle = TextStyle(
    color = Color(0xFF6B7F98),
    fontSize = 5.5.sp,
    fontWeight = FontWeight.SemiBold,
    letterSpacing = 0.8.sp,
)

private const val MAX_TRACKED_POINTERS = 8

/** Pool fixe sans allocation pour les halos tactiles (jusqu'à 8 doigts). */
private class ActiveHaloPool {
    val active = BooleanArray(MAX_TRACKED_POINTERS)
    val xs = FloatArray(MAX_TRACKED_POINTERS)
    val ys = FloatArray(MAX_TRACKED_POINTERS)

    fun clear() {
        for (i in 0 until MAX_TRACKED_POINTERS) {
            active[i] = false
        }
    }
}

/**
 * Multi-touch dotted trackpad supporting all 3 scroll gestures:
 * 1. Two-finger drag anywhere on the dotted area -> vertical & horizontal scrolling (14 dp/step).
 * 2. One-finger drag on the graduated SCROLL rail on the right edge -> one-handed scrolling (12 dp/step).
 * 3. Holding the center MIDDLE/SCROLL pill (`scrollModeHeld = true`) and dragging on the pad -> scrolling.
 *
 * Optimized for Android 13 Go: zero allocations in the pointer loop, cached Brushes/Paths/dots/TextLayout,
 * 2 dp cursor start threshold, and 8 ms (~120 Hz) subpixel accumulator.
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
    moveScalePxPerDp: Float = 1.55f,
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
    val halos = remember { ActiveHaloPool() }
    val bgBrush = remember { Brush.verticalGradient(listOf(PadBgTop, PadBgBottom)) }
    val shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }

    var railActive by remember { mutableStateOf(false) }
    var railThumbFrac by remember { mutableFloatStateOf(0.5f) }
    var fxFrameTick by remember { mutableLongStateOf(0L) }
    var fxActive by remember { mutableStateOf(false) }

    // Accumulateur sous-pixel haute fréquence (~120 Hz, vidage toutes les 8 ms).
    val moveLock = remember { Any() }
    val pendingMove = remember { FloatArray(2) }
    var isDraggingMove by remember { mutableStateOf(false) }

    fun flushPendingMove() {
        val dx: Int
        val dy: Int
        synchronized(moveLock) {
            dx = pendingMove[0].toInt()
            dy = pendingMove[1].toInt()
            if (dx != 0 || dy != 0) {
                pendingMove[0] -= dx
                pendingMove[1] -= dy
            }
        }
        if (dx != 0 || dy != 0) {
            latestMove.value(dx, dy)
        }
    }

    LaunchedEffect(isDraggingMove) {
        while (isDraggingMove && isActive) {
            flushPendingMove()
            delay(8L)
        }
    }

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

    Box(
        modifier = modifier
            .clip(shape)
            .background(bgBrush)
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
                        val moveThresholdPx = 2.dp.toPx()
                        val tapSlopPx = viewConfiguration.touchSlop
                        val moveScale = moveScalePxPerDp / density
                        val scrollStepPx = 14.dp.toPx()
                        val tracker = TrackpadMouseDeltaTracker()
                        val singleDelta = FloatArray(2)

                        awaitPointerEventScope {
                            while (true) {
                                var maxPointers = 0
                                var moveStarted = false
                                var tapCancelled = false
                                var rawTravel = 0f
                                var accumScrollV = 0f
                                var accumScrollH = 0f
                                var lastSingleX = 0f
                                var lastSingleY = 0f
                                var hasLastCentroid = false
                                var lastCentroidX = 0f
                                var lastCentroidY = 0f
                                tracker.reset()

                                val firstEvent = awaitPointerEvent()
                                val firstChanges = firstEvent.changes
                                var initialCount = 0
                                var sumInitX = 0f
                                var sumInitY = 0f
                                halos.clear()

                                for (i in 0 until firstChanges.size) {
                                    val c = firstChanges[i]
                                    if (!c.pressed) continue
                                    val px = c.position.x
                                    val py = c.position.y
                                    if (initialCount == 0) {
                                        tracker.anchor(c.id)
                                        lastSingleX = px
                                        lastSingleY = py
                                        c.consume()
                                    }
                                    if (initialCount < MAX_TRACKED_POINTERS) {
                                        halos.active[initialCount] = true
                                        halos.xs[initialCount] = px
                                        halos.ys[initialCount] = py
                                    }
                                    sumInitX += px
                                    sumInitY += py
                                    initialCount++
                                }
                                if (initialCount == 0) continue

                                val now0 = SystemClock.uptimeMillis()
                                shockwaves.spawn(Offset(lastSingleX, lastSingleY), 32f * density, PadAccent, now0)
                                comet.add(Offset(lastSingleX, lastSingleY), now0)
                                fxActive = true
                                fxFrameTick = now0

                                maxPointers = initialCount
                                if (initialCount >= 2) {
                                    tracker.reset()
                                    lastSingleX = sumInitX / initialCount
                                    lastSingleY = sumInitY / initialCount
                                    hasLastCentroid = true
                                    lastCentroidX = sumInitX / initialCount
                                    lastCentroidY = sumInitY / initialCount
                                }

                                while (true) {
                                    val event = awaitPointerEvent()
                                    val changes = event.changes
                                    val now = SystemClock.uptimeMillis()

                                    var pressedCount = 0
                                    var sumX = 0f
                                    var sumY = 0f
                                    var firstPressedIdx = -1
                                    var singlePressedIdx = -1
                                    halos.clear()

                                    for (i in 0 until changes.size) {
                                        val c = changes[i]
                                        if (!c.pressed) continue
                                        if (firstPressedIdx < 0) firstPressedIdx = i
                                        singlePressedIdx = i
                                        val px = c.position.x
                                        val py = c.position.y
                                        if (pressedCount < MAX_TRACKED_POINTERS) {
                                            halos.active[pressedCount] = true
                                            halos.xs[pressedCount] = px
                                            halos.ys[pressedCount] = py
                                        }
                                        sumX += px
                                        sumY += py
                                        pressedCount++
                                    }

                                    if (pressedCount == 0) break
                                    if (pressedCount > maxPointers) maxPointers = pressedCount

                                    if (pressedCount >= 2) {
                                        // Scroll à deux doigts : aucun déplacement curseur (dx = 0, dy = 0).
                                        // On réinitialise activePointerId afin d'éviter tout saut lors de la
                                        // transition 2 doigts -> 1 doigt.
                                        isDraggingMove = false
                                        synchronized(moveLock) {
                                            pendingMove[0] = 0f
                                            pendingMove[1] = 0f
                                        }
                                        tracker.reset()
                                        val cx = sumX / pressedCount
                                        val cy = sumY / pressedCount
                                        if (hasLastCentroid) {
                                            val dx = cx - lastCentroidX
                                            val dy = cy - lastCentroidY
                                            rawTravel += hypot(dx, dy)
                                            if (rawTravel > tapSlopPx) tapCancelled = true
                                            if (rawTravel > moveThresholdPx) moveStarted = true
                                            accumScrollV += dy
                                            accumScrollH += dx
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
                                            comet.add(Offset(cx, cy), now)
                                            fxActive = true
                                            fxFrameTick = now
                                        }
                                        hasLastCentroid = true
                                        lastCentroidX = cx
                                        lastCentroidY = cy
                                    } else {
                                        hasLastCentroid = false
                                        // Index du seul doigt encore posé (jamais forcément changes[0]).
                                        val p = changes[singlePressedIdx]
                                        val px = p.position.x
                                        val py = p.position.y
                                        // Delta exact = change.position - change.previousPosition pour ce même
                                        // pointerId. Première frame de contact ou retour 2 doigts -> 1 doigt :
                                        // le tracker renvoie false et delta = 0 (aucun saut).
                                        val hasDelta = tracker.onSinglePointer(
                                            pointerId = p.id,
                                            x = px,
                                            y = py,
                                            previousX = p.previousPosition.x,
                                            previousY = p.previousPosition.y,
                                            out = singleDelta,
                                        )
                                        val deltaX = if (hasDelta) singleDelta[0] else 0f
                                        val deltaY = if (hasDelta) singleDelta[1] else 0f
                                        lastSingleX = px
                                        lastSingleY = py
                                        rawTravel += hypot(deltaX, deltaY)
                                        if (!tapCancelled && rawTravel > tapSlopPx) tapCancelled = true
                                        if (!moveStarted && rawTravel > moveThresholdPx) moveStarted = true
                                        if (moveStarted && (deltaX != 0f || deltaY != 0f)) {
                                            if (latestScrollHeld.value) {
                                                isDraggingMove = false
                                                accumScrollV += deltaY
                                                accumScrollH += deltaX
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
                                                // Courbe d'accélération douce façon pavé tactile Windows.
                                                val distDp = hypot(deltaX, deltaY) / density
                                                val accel = (0.95f + (distDp * 0.14f)).coerceIn(0.95f, 2.5f)
                                                synchronized(moveLock) {
                                                    pendingMove[0] += deltaX * moveScale * accel
                                                    pendingMove[1] += deltaY * moveScale * accel
                                                }
                                                if (!isDraggingMove) isDraggingMove = true
                                            }
                                            comet.add(p.position, now)
                                            fxActive = true
                                            fxFrameTick = now
                                        }
                                    }

                                    // Consommer après mise à jour de l'état de suivi.
                                    for (i in 0 until changes.size) {
                                        if (changes[i].pressed) changes[i].consume()
                                    }
                                }
                                isDraggingMove = false
                                tracker.reset()
                                flushPendingMove()
                                halos.clear()

                                if (!tapCancelled) {
                                    val nowUp = SystemClock.uptimeMillis()
                                    val tapPos = Offset(lastSingleX, lastSingleY)
                                    if (maxPointers >= 2) {
                                        shockwaves.spawn(tapPos, 40f * density, Color(0xFF9F7BFF), nowUp)
                                        haptics.buttonPress()
                                        latestRightClick.value()
                                    } else {
                                        shockwaves.spawn(tapPos, 36f * density, PadAccent, nowUp)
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
                Spacer(
                    Modifier
                        .fillMaxSize()
                        .drawWithCache {
                            // Pré-calcul des coordonnées de points (even / odd) : 0 allocation par frame.
                            val evenDots: List<Offset>
                            val oddDots: List<Offset>
                            val dotStrokePx = 2.1.dp.toPx()
                            if (showDots) {
                                val step = 15.dp.toPx()
                                val margin = 4.dp.toPx()
                                val evens = ArrayList<Offset>(128)
                                val odds = ArrayList<Offset>(128)
                                var y = step * 0.7f
                                var row = 0
                                while (y < size.height - margin) {
                                    var x = step * 0.7f
                                    val target = if (row % 2 == 0) evens else odds
                                    while (x < size.width - margin) {
                                        target.add(Offset(x, y))
                                        x += step
                                    }
                                    y += step
                                    row++
                                }
                                evenDots = evens
                                oddDots = odds
                            } else {
                                evenDots = emptyList()
                                oddDots = emptyList()
                            }

                            val cx = size.width * 0.5f
                            val cy = size.height * 0.5f
                            val armW = (size.width * 0.14f).coerceAtMost(96.dp.toPx())
                            val armH = (size.height * 0.34f).coerceAtMost(64.dp.toPx())
                            val crossStrokePx = 1.1.dp.toPx()
                            val crossHBrush = Brush.horizontalGradient(
                                colors = listOf(Color.Transparent, PadCrosshairColor, Color.Transparent),
                                startX = cx - armW,
                                endX = cx + armW,
                            )
                            val crossVBrush = Brush.verticalGradient(
                                colors = listOf(Color.Transparent, PadCrosshairColor, Color.Transparent),
                                startY = cy - armH,
                                endY = cy + armH,
                            )
                            val scrollGlowBrush = Brush.verticalGradient(
                                colors = listOf(PadScrollGlowColor, Color.Transparent, PadScrollGlowColor),
                            )
                            val haloRadius = 42.dp.toPx()
                            val haloBrush = Brush.radialGradient(
                                colors = listOf(PadAccent.copy(alpha = 0.24f), Color.Transparent),
                                center = Offset.Zero,
                                radius = haloRadius,
                            )
                            val haloCoreRadius = 2.8.dp.toPx()
                            val cometStrokePx = 4.5.dp.toPx()
                            val cometColor = if (scrollModeHeld) Color(0xFF66F2D5) else PadAccent

                            onDrawBehind {
                                val nowMs = fxFrameTick

                                if (showDots) {
                                    if (evenDots.isNotEmpty()) {
                                        drawPoints(evenDots, PointMode.Points, PadDotEven, strokeWidth = dotStrokePx, cap = StrokeCap.Round)
                                    }
                                    if (oddDots.isNotEmpty()) {
                                        drawPoints(oddDots, PointMode.Points, PadDotOdd, strokeWidth = dotStrokePx, cap = StrokeCap.Round)
                                    }
                                }

                                if (showCrosshair) {
                                    drawLine(
                                        brush = crossHBrush,
                                        start = Offset(cx - armW, cy),
                                        end = Offset(cx + armW, cy),
                                        strokeWidth = crossStrokePx,
                                    )
                                    drawLine(
                                        brush = crossVBrush,
                                        start = Offset(cx, cy - armH),
                                        end = Offset(cx, cy + armH),
                                        strokeWidth = crossStrokePx,
                                    )
                                }

                                if (scrollModeHeld) {
                                    drawRect(brush = scrollGlowBrush)
                                }

                                for (i in 0 until MAX_TRACKED_POINTERS) {
                                    if (!halos.active[i]) continue
                                    val px = halos.xs[i]
                                    val py = halos.ys[i]
                                    translate(left = px, top = py) {
                                        drawCircle(brush = haloBrush, radius = haloRadius, center = Offset.Zero)
                                    }
                                    drawCircle(Color.White.copy(alpha = 0.85f), haloCoreRadius, Offset(px, py))
                                }

                                comet.draw(this, cometColor, maxStrokeWidth = cometStrokePx, nowMs = nowMs)
                                shockwaves.draw(this, nowMs = nowMs)
                            }
                        },
                )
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
                            val scrollStepPx = 12.dp.toPx()
                            awaitPointerEventScope {
                                while (true) {
                                    var accum = 0f
                                    val firstEvent = awaitPointerEvent()
                                    val firstChanges = firstEvent.changes
                                    var downIdx = -1
                                    for (i in 0 until firstChanges.size) {
                                        if (firstChanges[i].pressed) {
                                            downIdx = i
                                            break
                                        }
                                    }
                                    if (downIdx < 0) continue
                                    val down = firstChanges[downIdx]
                                    val downId = down.id
                                    railActive = true
                                    var lastY = down.position.y
                                    val safeH = size.height.coerceAtLeast(1)
                                    railThumbFrac = (lastY / safeH).coerceIn(0.12f, 0.88f)
                                    haptics.buttonPress()
                                    down.consume()

                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val changes = event.changes
                                        var idx = -1
                                        for (i in 0 until changes.size) {
                                            if (changes[i].id == downId) {
                                                idx = i
                                                break
                                            }
                                        }
                                        if (idx < 0) break
                                        val p = changes[idx]
                                        if (!p.pressed) break
                                        val dy = p.position.y - lastY
                                        lastY = p.position.y
                                        railThumbFrac = (lastY / safeH).coerceIn(0.12f, 0.88f)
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
                        }
                        .drawWithCache {
                            val cx = size.width * 0.5f
                            val chev = 4.dp.toPx()
                            val upY = 12.dp.toPx()
                            val downY = size.height - 12.dp.toPx()
                            val upPath = Path().apply {
                                moveTo(cx - chev, upY + chev * 0.6f)
                                lineTo(cx, upY - chev * 0.5f)
                                lineTo(cx + chev, upY + chev * 0.6f)
                            }
                            val downPath = Path().apply {
                                moveTo(cx - chev, downY - chev * 0.6f)
                                lineTo(cx, downY + chev * 0.5f)
                                lineTo(cx + chev, downY - chev * 0.6f)
                            }
                            val dividerStroke = 1.dp.toPx()
                            val chevStroke = Stroke(1.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                            val top = 24.dp.toPx()
                            val bot = size.height - 24.dp.toPx()
                            val span = (bot - top).coerceAtLeast(10f)
                            val tickCount = ((span / 7.dp.toPx()).toInt()).coerceIn(6, 28)
                            val majorTicks = ArrayList<Offset>((tickCount / 4 + 2) * 2)
                            val minorTicks = ArrayList<Offset>(tickCount * 2)
                            for (i in 0..tickCount) {
                                val ty = top + span * (i.toFloat() / tickCount)
                                val major = i % 4 == 0
                                val halfW = if (major) size.width * 0.28f else size.width * 0.16f
                                val target = if (major) majorTicks else minorTicks
                                target.add(Offset(cx - halfW, ty))
                                target.add(Offset(cx + halfW, ty))
                            }
                            val activeThumbW = size.width * 0.56f
                            val idleThumbW = size.width * 0.48f
                            val thumbCorner = CornerRadius(6.dp.toPx())
                            val thumbCoreCorner = CornerRadius(2.dp.toPx())
                            val thumbCoreH = 3.2.dp.toPx()
                            val thumbBrushActive = Brush.horizontalGradient(
                                colors = listOf(PadAccent.copy(alpha = 0.7f), Color.White, PadAccent.copy(alpha = 0.7f)),
                                startX = cx - activeThumbW * 0.5f,
                                endX = cx + activeThumbW * 0.5f,
                            )
                            val thumbBrushIdle = Brush.horizontalGradient(
                                colors = listOf(PadAccent.copy(alpha = 0.7f), Color.White, PadAccent.copy(alpha = 0.7f)),
                                startX = cx - idleThumbW * 0.5f,
                                endX = cx + idleThumbW * 0.5f,
                            )
                            val scrollLabelLayout = if (size.height > 120.dp.toPx()) {
                                textMeasurer.measure(text = "SCROLL", style = PadScrollLabelStyle)
                            } else {
                                null
                            }
                            val scrollLabelTopLeft = scrollLabelLayout?.let {
                                Offset((size.width - it.size.width) * 0.5f, size.height - 22.dp.toPx() - it.size.height)
                            }

                            onDrawBehind {
                                drawLine(
                                    color = if (railActive) PadRailDividerActive else PadRailDividerIdle,
                                    start = Offset(0f, 0f),
                                    end = Offset(0f, size.height),
                                    strokeWidth = dividerStroke,
                                )

                                val chevCol = if (railActive) PadAccent else PadRailChevronIdle
                                drawPath(upPath, chevCol, style = chevStroke)
                                drawPath(downPath, chevCol, style = chevStroke)

                                if (majorTicks.isNotEmpty()) {
                                    drawPoints(majorTicks, PointMode.Lines, PadRailTickMajor, strokeWidth = dividerStroke, cap = StrokeCap.Round)
                                }
                                if (minorTicks.isNotEmpty()) {
                                    drawPoints(minorTicks, PointMode.Lines, PadRailTickMinor, strokeWidth = dividerStroke, cap = StrokeCap.Round)
                                }

                                val thumbY = top + span * railThumbFrac
                                val thumbH = if (railActive) 20.dp.toPx() else 12.dp.toPx()
                                val thumbW = if (railActive) activeThumbW else idleThumbW
                                drawRoundRect(
                                    color = if (railActive) PadRailThumbHaloActive else PadRailThumbHaloIdle,
                                    topLeft = Offset(cx - thumbW * 0.75f, thumbY - thumbH * 0.75f),
                                    size = Size(thumbW * 1.5f, thumbH * 1.5f),
                                    cornerRadius = thumbCorner,
                                )
                                drawRoundRect(
                                    brush = if (railActive) thumbBrushActive else thumbBrushIdle,
                                    topLeft = Offset(cx - thumbW * 0.5f, thumbY - thumbCoreH * 0.5f),
                                    size = Size(thumbW, thumbCoreH),
                                    cornerRadius = thumbCoreCorner,
                                )

                                if (scrollLabelLayout != null && scrollLabelTopLeft != null) {
                                    drawText(scrollLabelLayout, topLeft = scrollLabelTopLeft)
                                }
                            }
                        },
                )
            }
        }
    }
}
