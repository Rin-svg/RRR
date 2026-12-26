package com.rrr.app.ui.control.gamepad

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

// ─────────────────────────────────────────────────────────────────────────────
// Neon glow primitives (layered alpha strokes/gradients — GPU-safe everywhere)
// ─────────────────────────────────────────────────────────────────────────────

fun DrawScope.drawGlowPath(
    path: Path,
    color: Color,
    coreWidth: Float = 2.0f,
    intensity: Float = 1.0f,
    cap: StrokeCap = StrokeCap.Round,
    join: StrokeJoin = StrokeJoin.Round,
) {
    val a = intensity.coerceIn(0f, 1.8f)
    drawPath(path, color.copy(alpha = (0.06f * a).coerceAtMost(1f)), style = Stroke(coreWidth * 8.5f, cap = cap, join = join))
    drawPath(path, color.copy(alpha = (0.12f * a).coerceAtMost(1f)), style = Stroke(coreWidth * 5.0f, cap = cap, join = join))
    drawPath(path, color.copy(alpha = (0.24f * a).coerceAtMost(1f)), style = Stroke(coreWidth * 2.8f, cap = cap, join = join))
    drawPath(path, color.copy(alpha = (0.88f * a).coerceAtMost(1f)), style = Stroke(coreWidth, cap = cap, join = join))
}

fun DrawScope.drawGlowCircle(
    center: Offset,
    radius: Float,
    color: Color,
    coreWidth: Float = 2.0f,
    intensity: Float = 1.0f,
    brightCore: Boolean = false,
) {
    val a = intensity.coerceIn(0f, 1.8f)
    // Soft radial ambient halo around ring
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                Color.Transparent,
                color.copy(alpha = (0.14f * a).coerceAtMost(1f)),
                color.copy(alpha = (0.05f * a).coerceAtMost(1f)),
                Color.Transparent,
            ),
            center = center,
            radius = radius * 1.48f,
        ),
        radius = radius * 1.48f,
        center = center,
    )
    drawCircle(color.copy(alpha = (0.08f * a).coerceAtMost(1f)), radius, center, style = Stroke(coreWidth * 6.5f))
    drawCircle(color.copy(alpha = (0.18f * a).coerceAtMost(1f)), radius, center, style = Stroke(coreWidth * 3.6f))
    drawCircle(color.copy(alpha = (0.42f * a).coerceAtMost(1f)), radius, center, style = Stroke(coreWidth * 1.9f))
    drawCircle(color.copy(alpha = (0.95f * a).coerceAtMost(1f)), radius, center, style = Stroke(coreWidth))
    if (brightCore) {
        drawCircle(Color.White.copy(alpha = (0.65f * a).coerceAtMost(1f)), radius, center, style = Stroke(coreWidth * 0.48f))
    }
}

fun DrawScope.drawGlowLine(
    start: Offset,
    end: Offset,
    color: Color,
    coreWidth: Float = 2.4f,
    intensity: Float = 1.0f,
) {
    val a = intensity.coerceIn(0f, 1.8f)
    drawLine(color.copy(alpha = (0.08f * a).coerceAtMost(1f)), start, end, strokeWidth = coreWidth * 7.5f, cap = StrokeCap.Round)
    drawLine(color.copy(alpha = (0.18f * a).coerceAtMost(1f)), start, end, strokeWidth = coreWidth * 4.2f, cap = StrokeCap.Round)
    drawLine(color.copy(alpha = (0.38f * a).coerceAtMost(1f)), start, end, strokeWidth = coreWidth * 2.1f, cap = StrokeCap.Round)
    drawLine(color.copy(alpha = (0.92f * a).coerceAtMost(1f)), start, end, strokeWidth = coreWidth, cap = StrokeCap.Round)
    drawLine(Color.White.copy(alpha = (0.72f * a).coerceAtMost(1f)), start, end, strokeWidth = coreWidth * 0.42f, cap = StrokeCap.Round)
}

fun DrawScope.drawGlowRoundRect(
    topLeft: Offset,
    size: Size,
    cornerRadius: Float,
    color: Color,
    coreWidth: Float = 1.8f,
    intensity: Float = 1.0f,
) {
    val a = intensity.coerceIn(0f, 1.8f)
    val cr = CornerRadius(cornerRadius, cornerRadius)
    drawRoundRect(color.copy(alpha = (0.08f * a).coerceAtMost(1f)), topLeft, size, cr, style = Stroke(coreWidth * 6f))
    drawRoundRect(color.copy(alpha = (0.18f * a).coerceAtMost(1f)), topLeft, size, cr, style = Stroke(coreWidth * 3.2f))
    drawRoundRect(color.copy(alpha = (0.40f * a).coerceAtMost(1f)), topLeft, size, cr, style = Stroke(coreWidth * 1.7f))
    drawRoundRect(color.copy(alpha = (0.92f * a).coerceAtMost(1f)), topLeft, size, cr, style = Stroke(coreWidth))
}

// ─────────────────────────────────────────────────────────────────────────────
// Typography helper (crisp pixel-aligned Canvas text via TextMeasurer)
// ─────────────────────────────────────────────────────────────────────────────

fun DrawScope.drawDesignText(
    textMeasurer: TextMeasurer,
    density: Density,
    text: String,
    center: Offset,
    sizeUnits: Float,
    color: Color,
    weight: FontWeight = FontWeight.SemiBold,
    letterSpacingUnits: Float = 0f,
    align: TextAlign = TextAlign.Center,
    anchorStart: Boolean = false,
    anchorEnd: Boolean = false,
) {
    // Density.toSp() converts px -> sp directly (accounting for density & fontScale),
    // so text renders at exact design-unit height inside the scaled Canvas.
    val spValue = with(density) { sizeUnits.toSp() }
    val lsSp = if (letterSpacingUnits != 0f) with(density) { letterSpacingUnits.toSp() } else 0.sp
    val result = textMeasurer.measure(
        text = text,
        style = TextStyle(
            color = color,
            fontSize = spValue,
            fontWeight = weight,
            letterSpacing = lsSp,
            textAlign = align,
        ),
        maxLines = 1,
        softWrap = false,
    )
    val x = when {
        anchorStart -> center.x
        anchorEnd -> center.x - result.size.width
        else -> center.x - result.size.width * 0.5f
    }
    val y = center.y - result.size.height * 0.5f
    drawText(result, topLeft = Offset(x, y))
}

fun measureDesignTextWidth(
    textMeasurer: TextMeasurer,
    density: Density,
    text: String,
    sizeUnits: Float,
    weight: FontWeight = FontWeight.SemiBold,
    letterSpacingUnits: Float = 0f,
): Float {
    val spValue = with(density) { sizeUnits.toSp() }
    val lsSp = if (letterSpacingUnits != 0f) with(density) { letterSpacingUnits.toSp() } else 0.sp
    return textMeasurer.measure(
        text = text,
        style = TextStyle(fontSize = spValue, fontWeight = weight, letterSpacing = lsSp),
        maxLines = 1,
        softWrap = false,
    ).size.width.toFloat()
}

// ─────────────────────────────────────────────────────────────────────────────
// Curved metallic shoulder trigger / bumper
// ─────────────────────────────────────────────────────────────────────────────

fun DrawScope.drawShoulderButton(
    path: Path,
    bounds: Rect,
    label: String,
    textMeasurer: TextMeasurer,
    density: Density,
    glowColor: Color,
    rimHighlight: Color,
    labelColor: Color,
    pressAmount: Float,
    isXboxBottomGlow: Boolean = false,
    labelOffset: Offset = Offset.Zero,
) {
    val p = pressAmount.coerceIn(0f, 1f)
    val glowBoost = 1f + p * 0.65f
    // Mechanical compression + slight downward press travel so bumpers/triggers visibly sink in
    val pressScale = 1f - 0.10f * p
    val pressDropY = 3.2f * p

    // Recessed cavity shadow stays anchored behind the sinking cap
    if (p > 0.02f) {
        drawPath(path, Color.Black.copy(alpha = 0.68f * p))
    }

    withTransform({
        translate(left = 0f, top = pressDropY)
        scale(scaleX = pressScale, scaleY = pressScale, pivot = bounds.center)
    }) {

    // Drop shadow underneath shoulder button
    withTransform({ translate(0f, 4f) }) {
        drawPath(path, Color.Black.copy(alpha = 0.55f))
    }

    // Outer ambient bloom (smooth vertical gradient for Xbox so there is never a hard cutoff!)
    if (isXboxBottomGlow) {
        val vGlow = Brush.verticalGradient(
            colors = listOf(Color.Transparent, glowColor.copy(alpha = 0.14f * glowBoost), glowColor.copy(alpha = 0.92f * glowBoost)),
            startY = bounds.top + bounds.height * 0.22f,
            endY = bounds.bottom,
        )
        drawPath(path, brush = Brush.verticalGradient(
            colors = listOf(Color.Transparent, glowColor.copy(alpha = 0.05f * glowBoost), glowColor.copy(alpha = 0.14f * glowBoost)),
            startY = bounds.top + bounds.height * 0.18f,
            endY = bounds.bottom,
        ), style = Stroke(18f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(path, brush = Brush.verticalGradient(
            colors = listOf(Color.Transparent, glowColor.copy(alpha = 0.10f * glowBoost), glowColor.copy(alpha = 0.28f * glowBoost)),
            startY = bounds.top + bounds.height * 0.20f,
            endY = bounds.bottom,
        ), style = Stroke(9f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(path, brush = vGlow, style = Stroke(2.4f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    } else {
        drawGlowPath(path, glowColor, coreWidth = 2.2f, intensity = 0.85f * glowBoost)
    }

    // Dark concave metallic body
    drawPath(
        path = path,
        brush = Brush.verticalGradient(
            colors = listOf(
                Color(0xFF2B3442).let { if (p > 0f) lerpColor(it, glowColor, p * 0.28f) else it },
                Color(0xFF19202B),
                Color(0xFF0E131A),
            ),
            startY = bounds.top,
            endY = bounds.bottom,
        ),
    )

    // Subtle interior gloss & pressed fill
    clipPath(path) {
        // Top specular glass highlight
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color.White.copy(alpha = 0.14f), Color.Transparent),
                startY = bounds.top,
                endY = bounds.top + bounds.height * 0.42f,
            ),
            topLeft = bounds.topLeft,
            size = bounds.size,
        )
        // Recessed inner contour line
        drawPath(path, Color.Black.copy(alpha = 0.55f), style = Stroke(width = 7f))
        // Bottom/rim internal bounce glow + warm progressive analog charge bar (0 -> 100%)
        if (isXboxBottomGlow) {
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color.Transparent, glowColor.copy(alpha = 0.22f)),
                    startY = bounds.top + bounds.height * 0.35f,
                    endY = bounds.bottom,
                ),
                topLeft = bounds.topLeft,
                size = bounds.size,
            )
        }
        if (p > 0.01f) {
            val fillH = bounds.height * p
            val fillTop = bounds.bottom - fillH
            val chargeWarm = lerpColor(glowColor, Color(0xFFFFB74D), (p * 0.85f).coerceIn(0f, 1f))
            val fullPulse = if (p >= 0.98f) 0.12f * ((System.nanoTime() / 45_000_000L) % 2L).toFloat() else 0f
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        lerpColor(chargeWarm, Color.White, 0.35f).copy(alpha = (0.58f * p + fullPulse).coerceAtMost(0.85f)),
                        chargeWarm.copy(alpha = (0.36f * p).coerceAtMost(0.65f)),
                        glowColor.copy(alpha = 0.14f),
                    ),
                    startY = fillTop,
                    endY = bounds.bottom,
                ),
                topLeft = Offset(bounds.left, fillTop),
                size = Size(bounds.width, fillH),
            )
            // Bright leading charge line inside trigger
            drawLine(
                color = lerpColor(chargeWarm, Color.White, 0.6f).copy(alpha = (0.85f + fullPulse).coerceAtMost(1f)),
                start = Offset(bounds.left + 8f, fillTop),
                end = Offset(bounds.right - 8f, fillTop),
                strokeWidth = 2.6f,
                cap = StrokeCap.Round,
            )
        }
        // Crisp inner bevel rim
        drawPath(
            path = path,
            brush = Brush.verticalGradient(
                colors = listOf(
                    rimHighlight.copy(alpha = if (isXboxBottomGlow) 0.22f else 0.78f),
                    glowColor.copy(alpha = if (isXboxBottomGlow) 0.85f else 0.45f),
                ),
                startY = bounds.top,
                endY = bounds.bottom,
            ),
            style = Stroke(width = 2.4f),
        )
    }

    // Bright edge line
    if (!isXboxBottomGlow) {
        drawPath(path, rimHighlight.copy(alpha = 0.70f + p * 0.30f), style = Stroke(width = 1.4f))
    } else {
        drawPath(
            path = path,
            brush = Brush.verticalGradient(
                colors = listOf(Color(0xFF4F6064).copy(alpha = 0.55f), glowColor.copy(alpha = 0.88f)),
                startY = bounds.top,
                endY = bounds.bottom,
            ),
            style = Stroke(width = 1.3f),
        )
    }

    // Label optically centered inside the button shape
    val textYOffset = if (p > 0f) 1.5f * p else 0f
    drawDesignText(
        textMeasurer = textMeasurer,
        density = density,
        text = label,
        center = Offset(bounds.center.x + labelOffset.x, bounds.center.y + labelOffset.y + textYOffset),
        sizeUnits = 26f,
        color = if (p > 0f) Color.White else labelColor,
        weight = FontWeight.Bold,
        letterSpacingUnits = 1.0f,
    )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Photorealistic analog stick with radial tick dial & concentric rubber cap
// ─────────────────────────────────────────────────────────────────────────────

fun DrawScope.drawAnalogStick(
    center: Offset,
    outerRadius: Float,
    stickValue: Offset, // x: -1..1 (right +), y: -1..1 (down +, matching InputState)
    ringColor: Color,
    ringInnerHighlight: Color,
    centerDotColor: Color? = null,
    isXboxStyle: Boolean = false,
    clicked: Boolean = false,
    tickOutside: Boolean = false,
) {
    val active = stickValue.getDistance() > 0.02f || clicked
    val boost = if (active) 1.35f else 1.0f
    val socketR = outerRadius * 0.74f
    val maxTravel = outerRadius * 0.30f
    val capPos = Offset(center.x + stickValue.x * maxTravel, center.y + stickValue.y * maxTravel)
    val capR = outerRadius * (if (clicked) 0.56f else 0.59f)

    // 1. Soft dark recessed collar behind outer ring
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(Color(0xFF161D28), Color(0xFF0A0D13), Color.Black.copy(alpha = 0.7f)),
            center = center,
            radius = outerRadius * 1.18f,
        ),
        radius = outerRadius * 1.18f,
        center = center,
    )

    // 2. Luminous outer ring (PS4/PS5 bright continuous ring; Xbox subtle ring + tick ring)
    if (isXboxStyle) {
        // Subtle ambient teal halo
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color.Transparent, ringColor.copy(alpha = 0.14f * boost), Color.Transparent),
                center = center,
                radius = outerRadius * 1.30f,
            ),
            radius = outerRadius * 1.30f,
            center = center,
        )
        drawCircle(ringColor.copy(alpha = 0.35f * boost), outerRadius * 0.90f, center, style = Stroke(1.4f))
        drawCircle(ringColor.copy(alpha = 0.65f * boost), outerRadius * 0.76f, center, style = Stroke(1.6f))
    } else {
        drawGlowCircle(
            center = center,
            radius = outerRadius,
            color = ringColor,
            coreWidth = 2.4f,
            intensity = 0.95f * boost,
            brightCore = true,
        )
        drawCircle(
            color = ringInnerHighlight.copy(alpha = 0.28f),
            radius = outerRadius - 3.5f,
            center = center,
            style = Stroke(1.2f),
        )
    }

    // 3. Radial tick marks (precision dial — ticks swept by stick angle light up brightly!)
    val mag = stickValue.getDistance().coerceIn(0f, 1f)
    val stickAngleDeg = if (mag > 0.06f) Math.toDegrees(atan2(stickValue.y.toDouble(), stickValue.x.toDouble())).toFloat() else 0f
    val halfSweep = 22f + 56f * mag
    val tickCount = if (isXboxStyle) 60 else 64
    for (i in 0 until tickCount) {
        val angleDeg = i * (360f / tickCount)
        val angleRad = angleDeg * (PI / 180.0)
        val isMajor = i % (tickCount / 12) == 0
        val angleDiff = if (mag > 0.06f) {
            var d = ((angleDeg - stickAngleDeg + 540f) % 360f) - 180f
            if (d < 0f) d = -d
            d
        } else 999f
        val litFactor = if (mag > 0.06f && angleDiff < halfSweep) {
            ((1f - angleDiff / halfSweep) * mag).coerceIn(0f, 1f)
        } else 0f

        val rInner = when {
            isXboxStyle -> outerRadius * 0.79f
            tickOutside -> outerRadius + 4f
            else -> outerRadius - (if (isMajor) 11f else 7.5f)
        }
        val rOuter = when {
            isXboxStyle -> outerRadius * (if (isMajor) 0.97f else 0.91f)
            tickOutside -> outerRadius + (if (isMajor) 15f else 9.5f)
            else -> outerRadius - 2.5f
        }
        val extraLen = litFactor * 4.5f
        val start = Offset(center.x + (cos(angleRad) * rInner).toFloat(), center.y + (sin(angleRad) * rInner).toFloat())
        val end = Offset(center.x + (cos(angleRad) * (rOuter + extraLen)).toFloat(), center.y + (sin(angleRad) * (rOuter + extraLen)).toFloat())
        val baseTickCol = if (isXboxStyle) ringColor else Color(0xFFC8DDF5)
        drawLine(
            color = lerpColor(baseTickCol, Color.White, litFactor * 0.65f).copy(
                alpha = ((if (isMajor) 0.58f else 0.30f) + litFactor * 0.45f).coerceAtMost(1f),
            ),
            start = start,
            end = end,
            strokeWidth = (if (isMajor) 1.7f else 1.0f) + litFactor * 1.4f,
            cap = StrokeCap.Round,
        )
    }

    // Xbox 4-way cardinal glowing triangle pips around the stick dial
    if (isXboxStyle) {
        val pipDist = outerRadius * 1.06f
        val pipSize = 7.5f
        listOf(0f, 90f, 180f, 270f).forEach { deg ->
            val rad = deg * (PI / 180.0)
            val pc = Offset(center.x + (cos(rad) * pipDist).toFloat(), center.y + (sin(rad) * pipDist).toFloat())
            val p = trianglePath(pc, pipSize, deg)
            drawPath(p, ringColor.copy(alpha = 0.25f), style = Stroke(4f, join = StrokeJoin.Round))
            drawPath(p, ringColor.copy(alpha = 0.85f))
        }
    }

    // 4. Deep dark recessed circular socket
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(Color(0xFF040609), Color(0xFF0B0F16), Color(0xFF1A222E)),
            center = center,
            radius = socketR,
        ),
        radius = socketR,
        center = center,
    )
    drawCircle(Color.White.copy(alpha = 0.08f), socketR, center, style = Stroke(1.2f))

    // 5. Rotating Brush.sweepGradient halo + directional active light arc when stick tilts
    if (mag > 0.05f) {
        val arcR = if (isXboxStyle) outerRadius * 0.89f else outerRadius
        rotate(degrees = stickAngleDeg, pivot = center) {
            drawCircle(
                brush = Brush.sweepGradient(
                    colorStops = arrayOf(
                        0.00f to Color.White.copy(alpha = 0.82f * mag),
                        0.12f to ringColor.copy(alpha = 0.55f * mag),
                        0.30f to ringColor.copy(alpha = 0.06f),
                        0.70f to ringColor.copy(alpha = 0.06f),
                        0.88f to ringColor.copy(alpha = 0.55f * mag),
                        1.00f to Color.White.copy(alpha = 0.82f * mag),
                    ),
                    center = center,
                ),
                radius = arcR,
                center = center,
                style = Stroke(width = 6.5f * (0.6f + 0.4f * mag)),
            )
        }
        val sweep = 24f + 84f * mag
        drawArc(
            color = ringColor.copy(alpha = 0.36f * mag),
            startAngle = stickAngleDeg - sweep * 0.5f,
            sweepAngle = sweep,
            useCenter = false,
            topLeft = Offset(center.x - arcR, center.y - arcR),
            size = Size(arcR * 2f, arcR * 2f),
            style = Stroke(width = 11f, cap = StrokeCap.Round),
        )
        drawArc(
            color = Color.White.copy(alpha = 0.88f * (0.4f + 0.6f * mag)),
            startAngle = stickAngleDeg - sweep * 0.5f,
            sweepAngle = sweep,
            useCenter = false,
            topLeft = Offset(center.x - arcR, center.y - arcR),
            size = Size(arcR * 2f, arcR * 2f),
            style = Stroke(width = 3.2f, cap = StrokeCap.Round),
        )
    }

    // 6. Cast shadow under the tilted thumbcap
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent),
            center = Offset(capPos.x, capPos.y + 8f),
            radius = capR * 1.15f,
        ),
        radius = capR * 1.15f,
        center = Offset(capPos.x, capPos.y + 8f),
    )

    // 7. Outer sculpted rubber skirt of thumbcap
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(Color(0xFF424A56), Color(0xFF232831), Color(0xFF10141B)),
            center = Offset(capPos.x - capR * 0.25f, capPos.y - capR * 0.28f),
            radius = capR * 1.15f,
        ),
        radius = capR,
        center = capPos,
    )
    // Specular rim catchlight on outer lip
    drawCircle(
        brush = Brush.linearGradient(
            colors = listOf(Color.White.copy(alpha = 0.28f), Color.Transparent, Color.Black.copy(alpha = 0.5f)),
            start = Offset(capPos.x - capR, capPos.y - capR),
            end = Offset(capPos.x + capR, capPos.y + capR),
        ),
        radius = capR - 1f,
        center = capPos,
        style = Stroke(2.2f),
    )

    // Concentric rubber grip rings
    val ringFactors = listOf(0.87f, 0.78f, 0.70f)
    ringFactors.forEachIndexed { idx, f ->
        drawCircle(
            color = if (idx % 2 == 0) Color(0xFF0A0D12).copy(alpha = 0.65f) else Color.White.copy(alpha = 0.08f),
            radius = capR * f,
            center = capPos,
            style = Stroke(1.6f),
        )
    }

    // Concave matte center dish (opposite lighting gradient)
    val dishR = capR * 0.62f
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(Color(0xFF161B23), Color(0xFF1E242E), Color(0xFF2E3540)),
            center = Offset(capPos.x + dishR * 0.22f, capPos.y + dishR * 0.22f),
            radius = dishR * 1.15f,
        ),
        radius = dishR,
        center = capPos,
    )
    drawCircle(Color.Black.copy(alpha = 0.45f), dishR, capPos, style = Stroke(1.6f))

    // Fine rubber texture circles inside dish
    drawCircle(Color.White.copy(alpha = 0.05f), dishR * 0.80f, capPos, style = Stroke(1.0f))
    drawCircle(Color.Black.copy(alpha = 0.25f), dishR * 0.62f, capPos, style = Stroke(1.0f))

    // Xbox subtle crosshair lines on the thumbcap
    if (isXboxStyle) {
        val crossOuter = dishR * 0.90f
        val crossInner = dishR * 0.36f
        val lineColor = (centerDotColor ?: ringColor).copy(alpha = 0.45f)
        drawLine(lineColor, Offset(capPos.x - crossOuter, capPos.y), Offset(capPos.x - crossInner, capPos.y), 1.4f)
        drawLine(lineColor, Offset(capPos.x + crossInner, capPos.y), Offset(capPos.x + crossOuter, capPos.y), 1.4f)
        drawLine(lineColor, Offset(capPos.x, capPos.y - crossOuter), Offset(capPos.x, capPos.y - crossInner), 1.4f)
        drawLine(lineColor, Offset(capPos.x, capPos.y + crossInner), Offset(capPos.x, capPos.y + crossOuter), 1.4f)
        drawCircle(lineColor.copy(alpha = 0.35f), dishR * 0.36f, capPos, style = Stroke(1.2f))
    }

    // Signature glowing center dot (PS5 & Xbox)
    if (centerDotColor != null) {
        val dotAlpha = if (active) 1f else 0.85f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(centerDotColor.copy(alpha = 0.65f * dotAlpha), Color.Transparent),
                center = capPos,
                radius = 12f,
            ),
            radius = 12f,
            center = capPos,
        )
        drawCircle(centerDotColor.copy(alpha = dotAlpha), 3.4f, capPos)
        drawCircle(Color.White.copy(alpha = 0.85f), 1.6f, capPos)
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Dotted touchpad surface helper
// ─────────────────────────────────────────────────────────────────────────────

fun DrawScope.drawMicroDotGrid(
    bounds: Rect,
    clip: Path,
    spacing: Float = 9.5f,
    dotRadius: Float = 1.15f,
    dotColor: Color = Color(0xFF475469),
) {
    clipPath(clip) {
        var y = bounds.top + spacing * 0.7f
        var row = 0
        while (y < bounds.bottom - spacing * 0.4f) {
            var x = bounds.left + spacing * 0.7f
            while (x < bounds.right - spacing * 0.4f) {
                drawCircle(dotColor.copy(alpha = if (row % 2 == 0) 0.50f else 0.38f), dotRadius, Offset(x, y))
                x += spacing
            }
            y += spacing
            row++
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Neon circular face button (PlayStation △ ○ ✕ □ and Xbox Y B A X)
// ─────────────────────────────────────────────────────────────────────────────

fun DrawScope.drawNeonFaceButton(
    center: Offset,
    radius: Float,
    color: Color,
    pressed: Boolean,
    tactileMark: Boolean = false,
    drawSymbol: DrawScope.(Offset, Float, Color) -> Unit,
) {
    val boost = if (pressed) 1.45f else 1.0f

    // 1. Anchored recessed socket well — stays at full radius so shrinking button visibly sinks INTO it!
    drawCircle(
        color = Color(0xFF040609).copy(alpha = if (pressed) 0.92f else 0.55f),
        radius = radius + 2.5f,
        center = center,
    )
    if (pressed) {
        // Subtle inner rim catchlight on bottom edge of the socket cavity
        drawArc(
            color = color.copy(alpha = 0.35f),
            startAngle = 25f,
            sweepAngle = 130f,
            useCenter = false,
            topLeft = Offset(center.x - radius - 1f, center.y - radius - 1f),
            size = Size((radius + 1f) * 2f, (radius + 1f) * 2f),
            style = Stroke(width = 1.6f, cap = StrokeCap.Round),
        )
    }

    // 2. Physical depressed cap (shrinks to 0.85f and drops slightly downward +2.8f)
    val capCenter = if (pressed) Offset(center.x, center.y + 2.8f) else center
    val r = if (pressed) radius * 0.85f else radius

    // Rich dark glass disc base with contained outer neon ambient spill
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                color.copy(alpha = if (pressed) 0.44f else 0.22f),
                color.copy(alpha = 0.06f),
                Color.Transparent,
            ),
            center = capCenter,
            radius = r * (if (pressed) 1.38f else 1.60f),
        ),
        radius = r * (if (pressed) 1.38f else 1.60f),
        center = capCenter,
    )
    drawCircle(
        brush = Brush.radialGradient(
            colors = if (pressed) {
                // Inverted concave shadow when pressed down into the shell
                listOf(
                    Color(0xFF080A0F),
                    lerpColor(Color(0xFF141A24), color, 0.26f),
                    lerpColor(Color(0xFF1E2634), color, 0.36f),
                )
            } else {
                listOf(
                    Color(0xFF232A36),
                    Color(0xFF11161E),
                    Color(0xFF0A0D12),
                )
            },
            center = if (pressed) Offset(capCenter.x, capCenter.y + r * 0.18f) else Offset(capCenter.x - r * 0.22f, capCenter.y - r * 0.28f),
            radius = r * 1.25f,
        ),
        radius = r,
        center = capCenter,
    )

    if (pressed) {
        // Concave dark top inner shadow reinforcing the "pushed in" depth
        drawArc(
            color = Color.Black.copy(alpha = 0.65f),
            startAngle = 200f,
            sweepAngle = 140f,
            useCenter = false,
            topLeft = Offset(capCenter.x - r + 2.5f, capCenter.y - r + 2.5f),
            size = Size((r - 2.5f) * 2f, (r - 2.5f) * 2f),
            style = Stroke(width = 3.8f, cap = StrokeCap.Round),
        )
    } else {
        // Glossy raised upper crescent reflection when released
        drawArc(
            color = Color.White.copy(alpha = 0.16f),
            startAngle = 205f,
            sweepAngle = 130f,
            useCenter = false,
            topLeft = Offset(capCenter.x - r + 4f, capCenter.y - r + 4f),
            size = Size((r - 4f) * 2f, (r - 4f) * 2f),
            style = Stroke(width = 2.0f, cap = StrokeCap.Round),
        )
    }

    // Double neon glowing ring
    drawGlowCircle(capCenter, r, color, coreWidth = if (pressed) 2.6f else 2.2f, intensity = 0.95f * boost, brightCore = true)
    drawCircle(color.copy(alpha = 0.30f * boost), r - 5f, capCenter, style = Stroke(1.1f))

    // Glowing symbol inside sinks with the cap
    drawSymbol(capCenter, r * 0.48f, if (pressed) Color.White else lerpColor(color, Color.White, 0.32f))

    // Repère tactile style F/J (barre sous le symbole) — repère central sur A / Croix
    // pour localiser le bouton action principal sans regarder l'écran.
    if (tactileMark) {
        val barW = r * 0.44f
        val barH = (r * 0.085f).coerceAtLeast(2.6f)
        val barTop = capCenter.y + r * 0.40f - barH * 0.5f
        drawRoundRect(
            color = color.copy(alpha = 0.55f),
            topLeft = Offset(capCenter.x - barW * 0.5f - 1.6f, barTop - 1.6f),
            size = Size(barW + 3.2f, barH + 3.2f),
            cornerRadius = CornerRadius((barH + 3.2f) * 0.5f),
        )
        drawRoundRect(
            color = if (pressed) Color.White else Color.White.copy(alpha = 0.92f),
            topLeft = Offset(capCenter.x - barW * 0.5f, barTop),
            size = Size(barW, barH),
            cornerRadius = CornerRadius(barH * 0.5f),
        )
    }
}

fun DrawScope.drawPsFaceSymbol(index: Int, center: Offset, halfSize: Float, color: Color, glowColor: Color) {
    when (index) {
        0 -> { // Triangle (top)
            val p = Path().apply {
                moveTo(center.x, center.y - halfSize * 0.95f)
                lineTo(center.x + halfSize * 1.02f, center.y + halfSize * 0.78f)
                lineTo(center.x - halfSize * 1.02f, center.y + halfSize * 0.78f)
                close()
            }
            drawGlowPath(p, glowColor, coreWidth = 3.2f, intensity = 0.95f)
            drawPath(p, color, style = Stroke(2.2f, join = StrokeJoin.Round))
        }
        1 -> { // Square (left)
            val s = halfSize * 1.62f
            val p = Path().apply {
                addRoundRect(RoundRect(Rect(center.x - s / 2f, center.y - s / 2f, center.x + s / 2f, center.y + s / 2f), CornerRadius(2.5f)))
            }
            drawGlowPath(p, glowColor, coreWidth = 3.2f, intensity = 0.95f)
            drawPath(p, color, style = Stroke(2.2f, join = StrokeJoin.Round))
        }
        2 -> { // Circle (right)
            drawGlowCircle(center, halfSize * 0.88f, glowColor, coreWidth = 3.2f, intensity = 0.95f)
            drawCircle(color, halfSize * 0.88f, center, style = Stroke(2.2f))
        }
        3 -> { // Cross (bottom)
            val s = halfSize * 0.82f
            drawGlowLine(Offset(center.x - s, center.y - s), Offset(center.x + s, center.y + s), glowColor, coreWidth = 3.2f, intensity = 0.95f)
            drawGlowLine(Offset(center.x + s, center.y - s), Offset(center.x - s, center.y + s), glowColor, coreWidth = 3.2f, intensity = 0.95f)
            drawLine(color, Offset(center.x - s, center.y - s), Offset(center.x + s, center.y + s), 2.2f, StrokeCap.Round)
            drawLine(color, Offset(center.x + s, center.y - s), Offset(center.x - s, center.y + s), 2.2f, StrokeCap.Round)
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Small vertical / tilted metallic pill button (SHARE / CREATE / OPTIONS)
// ─────────────────────────────────────────────────────────────────────────────

fun DrawScope.drawConsolePillButton(
    center: Offset,
    width: Float,
    height: Float,
    rotationDeg: Float,
    pressed: Boolean,
    accent: Color,
    label: String,
    labelY: Float,
    textMeasurer: TextMeasurer,
    density: Density,
) {
    rotate(rotationDeg, pivot = center) {
        val cavityW = width + 10f
        val cavityH = height + 10f
        // Recessed cavity
        drawRoundRect(
            color = Color(0xFF070A0F),
            topLeft = Offset(center.x - cavityW * 0.5f, center.y - cavityH * 0.5f),
            size = Size(cavityW, cavityH),
            cornerRadius = CornerRadius(cavityW * 0.5f),
        )
        if (pressed) {
            drawGlowRoundRect(
                topLeft = Offset(center.x - width * 0.5f, center.y - height * 0.5f),
                size = Size(width, height),
                cornerRadius = width * 0.5f,
                color = accent,
                coreWidth = 1.8f,
                intensity = 1.2f,
            )
        }
        // Raised dark metallic capsule
        drawRoundRect(
            brush = Brush.verticalGradient(
                colors = if (pressed) listOf(lerpColor(Color(0xFF3E4B5E), accent, 0.35f), Color(0xFF202A38))
                else listOf(Color(0xFF3E4756), Color(0xFF212834), Color(0xFF131820)),
                startY = center.y - height * 0.5f,
                endY = center.y + height * 0.5f,
            ),
            topLeft = Offset(center.x - width * 0.5f, center.y - height * 0.5f),
            size = Size(width, height),
            cornerRadius = CornerRadius(width * 0.5f),
        )
        drawRoundRect(
            color = Color.White.copy(alpha = if (pressed) 0.55f else 0.24f),
            topLeft = Offset(center.x - width * 0.5f, center.y - height * 0.5f),
            size = Size(width, height),
            cornerRadius = CornerRadius(width * 0.5f),
            style = Stroke(1.3f),
        )
    }
    drawDesignText(
        textMeasurer = textMeasurer,
        density = density,
        text = label,
        center = Offset(center.x, labelY),
        sizeUnits = 11.5f,
        color = if (pressed) Color.White else GamepadPalette.TextSecondary,
        weight = FontWeight.Medium,
        letterSpacingUnits = 0.6f,
    )
}

// ─────────────────────────────────────────────────────────────────────────────
// Brand & status vector glyphs
// ─────────────────────────────────────────────────────────────────────────────

fun DrawScope.drawPlayStationLogo(center: Offset, size: Float, color: Color) {
    val s = size * 0.5f
    // Upright P stem + rounded top loop
    val pStem = Path().apply {
        moveTo(center.x - s * 0.16f, center.y + s * 0.72f)
        lineTo(center.x - s * 0.16f, center.y - s * 0.76f)
        lineTo(center.x + s * 0.22f, center.y - s * 0.60f)
        cubicTo(
            center.x + s * 0.62f, center.y - s * 0.44f,
            center.x + s * 0.60f, center.y + s * 0.04f,
            center.x + s * 0.14f, center.y + s * 0.02f,
        )
        lineTo(center.x + s * 0.14f, center.y - s * 0.22f)
        cubicTo(
            center.x + s * 0.30f, center.y - s * 0.20f,
            center.x + s * 0.30f, center.y - s * 0.38f,
            center.x + s * 0.08f, center.y - s * 0.44f,
        )
        lineTo(center.x + s * 0.08f, center.y + s * 0.80f)
        close()
    }
    drawPath(pStem, color)

    // Sweeping horizontal S wing behind/under the P
    val sLeft = Path().apply {
        moveTo(center.x - s * 0.28f, center.y + s * 0.22f)
        cubicTo(
            center.x - s * 0.78f, center.y + s * 0.32f,
            center.x - s * 0.92f, center.y + s * 0.58f,
            center.x - s * 0.48f, center.y + s * 0.66f,
        )
        lineTo(center.x - s * 0.28f, center.y + s * 0.58f)
        lineTo(center.x - s * 0.28f, center.y + s * 0.42f)
        lineTo(center.x - s * 0.44f, center.y + s * 0.47f)
        cubicTo(
            center.x - s * 0.58f, center.y + s * 0.48f,
            center.x - s * 0.52f, center.y + s * 0.38f,
            center.x - s * 0.28f, center.y + s * 0.34f,
        )
        close()
    }
    drawPath(sLeft, color)

    val sRight = Path().apply {
        moveTo(center.x + s * 0.22f, center.y + s * 0.36f)
        cubicTo(
            center.x + s * 0.78f, center.y + s * 0.22f,
            center.x + s * 0.96f, center.y + s * 0.46f,
            center.x + s * 0.48f, center.y + s * 0.66f,
        )
        lineTo(center.x + s * 0.20f, center.y + s * 0.76f)
        lineTo(center.x + s * 0.20f, center.y + s * 0.56f)
        lineTo(center.x + s * 0.44f, center.y + s * 0.48f)
        cubicTo(
            center.x + s * 0.62f, center.y + s * 0.42f,
            center.x + s * 0.50f, center.y + s * 0.36f,
            center.x + s * 0.22f, center.y + s * 0.46f,
        )
        close()
    }
    drawPath(sRight, color)
}

fun DrawScope.drawXboxGuideOrb(center: Offset, radius: Float, pressed: Boolean) {
    val boost = if (pressed) 1.45f else 1.0f
    // Intense emerald ambient aura around the orb
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                GamepadPalette.XboxGreen.copy(alpha = 0.55f * boost),
                GamepadPalette.XboxGreen.copy(alpha = 0.22f * boost),
                GamepadPalette.XboxGreen.copy(alpha = 0.06f * boost),
                Color.Transparent,
            ),
            center = center,
            radius = radius * 2.15f,
        ),
        radius = radius * 2.15f,
        center = center,
    )

    // Metallic glowing rim
    drawGlowCircle(center, radius, GamepadPalette.XboxGreen, coreWidth = 2.2f, intensity = 0.95f * boost, brightCore = true)

    // Brushed silver-white sphere
    val spherePath = Path().apply {
        addOval(Rect(center.x - radius + 2f, center.y - radius + 2f, center.x + radius - 2f, center.y + radius - 2f))
    }
    clipPath(spherePath) {
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color(0xFFFFFFFF),
                    Color(0xFFD5E4DC),
                    Color(0xFF7D9A8B),
                    Color(0xFF283830),
                ),
                center = Offset(center.x - radius * 0.22f, center.y - radius * 0.32f),
                radius = radius * 1.45f,
            ),
            radius = radius,
            center = center,
        )

        // Iconic curved Xbox X ribbons
        val r = radius * 0.92f
        val xColor = Color(0xFF1A2D23)
        drawPath(
            path = Path().apply {
                moveTo(center.x - r * 0.60f, center.y - r * 0.66f)
                quadraticTo(center.x - r * 0.02f, center.y - r * 0.16f, center.x + r * 0.62f, center.y + r * 0.68f)
            },
            color = xColor,
            style = Stroke(width = radius * 0.27f, cap = StrokeCap.Round),
        )
        drawPath(
            path = Path().apply {
                moveTo(center.x + r * 0.60f, center.y - r * 0.66f)
                quadraticTo(center.x + r * 0.02f, center.y - r * 0.16f, center.x - r * 0.62f, center.y + r * 0.68f)
            },
            color = xColor,
            style = Stroke(width = radius * 0.27f, cap = StrokeCap.Round),
        )
        // Bright subtle specular glass highlight inside upper dome
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color.White.copy(alpha = 0.85f), Color.Transparent),
                center = Offset(center.x, center.y - r * 0.56f),
                radius = radius * 0.44f,
            ),
            radius = radius * 0.44f,
            center = Offset(center.x, center.y - r * 0.56f),
        )
        if (pressed) {
            drawCircle(GamepadPalette.XboxGreen.copy(alpha = 0.24f), radius, center)
        }
    }
}

fun DrawScope.drawWifiIcon(center: Offset, size: Float, color: Color) {
    val s = size * 0.5f
    val origin = Offset(center.x, center.y + s * 0.55f)
    listOf(0.55f, 1.05f, 1.55f).forEach { mult ->
        val r = s * mult
        drawArc(
            color = color,
            startAngle = 225f,
            sweepAngle = 90f,
            useCenter = false,
            topLeft = Offset(origin.x - r, origin.y - r),
            size = Size(r * 2f, r * 2f),
            style = Stroke(width = 1.6f, cap = StrokeCap.Round),
        )
    }
    drawCircle(color, 1.5f, origin)
}

fun DrawScope.drawBluetoothIcon(center: Offset, size: Float, color: Color) {
    val s = size * 0.46f
    val p = Path().apply {
        moveTo(center.x - s * 0.45f, center.y - s * 0.35f)
        lineTo(center.x + s * 0.50f, center.y + s * 0.42f)
        lineTo(center.x, center.y + s * 0.90f)
        lineTo(center.x, center.y - s * 0.90f)
        lineTo(center.x + s * 0.50f, center.y - s * 0.42f)
        lineTo(center.x - s * 0.45f, center.y + s * 0.35f)
    }
    drawPath(p, color, style = Stroke(width = 1.5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

fun DrawScope.drawUsbIcon(center: Offset, size: Float, color: Color) {
    val s = size * 0.46f
    drawLine(color, Offset(center.x, center.y + s * 0.85f), Offset(center.x, center.y - s * 0.72f), 1.5f, StrokeCap.Round)
    drawCircle(color, 1.8f, Offset(center.x, center.y + s * 0.82f))
    drawPath(
        Path().apply {
            moveTo(center.x - s * 0.28f, center.y - s * 0.45f)
            lineTo(center.x, center.y - s * 0.90f)
            lineTo(center.x + s * 0.28f, center.y - s * 0.45f)
            close()
        },
        color,
    )
    drawLine(color, Offset(center.x, center.y + s * 0.25f), Offset(center.x - s * 0.48f, center.y - s * 0.15f), 1.3f, StrokeCap.Round)
    drawCircle(color, 1.6f, Offset(center.x - s * 0.50f, center.y - s * 0.20f))
    drawLine(color, Offset(center.x, center.y + s * 0.12f), Offset(center.x + s * 0.48f, center.y - s * 0.28f), 1.3f, StrokeCap.Round)
    drawRect(color, Offset(center.x + s * 0.38f, center.y - s * 0.44f), Size(3.2f, 3.2f))
}

fun DrawScope.drawMicIcon(center: Offset, size: Float, color: Color, muted: Boolean) {
    val s = size * 0.46f
    drawRoundRect(
        color = color,
        topLeft = Offset(center.x - s * 0.32f, center.y - s * 0.88f),
        size = Size(s * 0.64f, s * 1.05f),
        cornerRadius = CornerRadius(s * 0.32f),
        style = Stroke(1.6f),
    )
    drawArc(
        color = color,
        startAngle = 0f,
        sweepAngle = 180f,
        useCenter = false,
        topLeft = Offset(center.x - s * 0.62f, center.y - s * 0.45f),
        size = Size(s * 1.24f, s * 0.92f),
        style = Stroke(1.5f, cap = StrokeCap.Round),
    )
    drawLine(color, Offset(center.x, center.y + s * 0.47f), Offset(center.x, center.y + s * 0.88f), 1.5f, StrokeCap.Round)
    drawLine(color, Offset(center.x - s * 0.36f, center.y + s * 0.88f), Offset(center.x + s * 0.36f, center.y + s * 0.88f), 1.5f, StrokeCap.Round)
    if (muted) {
        drawLine(color, Offset(center.x - s * 0.78f, center.y - s * 0.78f), Offset(center.x + s * 0.78f, center.y + s * 0.78f), 1.6f, StrokeCap.Round)
    }
}

fun DrawScope.drawViewIcon(center: Offset, size: Float, color: Color) {
    val s = size * 0.45f
    drawRoundRect(
        color = color,
        topLeft = Offset(center.x - s * 0.75f, center.y - s * 0.72f),
        size = Size(s * 0.98f, s * 0.90f),
        cornerRadius = CornerRadius(2f),
        style = Stroke(1.7f),
    )
    drawRoundRect(
        color = color,
        topLeft = Offset(center.x - s * 0.22f, center.y - s * 0.22f),
        size = Size(s * 0.98f, s * 0.90f),
        cornerRadius = CornerRadius(2f),
        style = Stroke(1.7f),
    )
}

fun DrawScope.drawMenuIcon(center: Offset, size: Float, color: Color) {
    val s = size * 0.48f
    listOf(-0.55f, 0f, 0.55f).forEach { y ->
        drawLine(color, Offset(center.x - s * 0.85f, center.y + s * y), Offset(center.x + s * 0.85f, center.y + s * y), 2.0f, StrokeCap.Round)
    }
}

fun DrawScope.drawShareIcon(center: Offset, size: Float, color: Color) {
    val s = size * 0.48f
    drawPath(
        Path().apply {
            moveTo(center.x - s * 0.75f, center.y + s * 0.05f)
            lineTo(center.x - s * 0.75f, center.y + s * 0.72f)
            lineTo(center.x + s * 0.75f, center.y + s * 0.72f)
            lineTo(center.x + s * 0.75f, center.y + s * 0.05f)
        },
        color,
        style = Stroke(1.7f, cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
    drawLine(color, Offset(center.x, center.y + s * 0.28f), Offset(center.x, center.y - s * 0.78f), 1.7f, StrokeCap.Round)
    drawPath(
        Path().apply {
            moveTo(center.x - s * 0.36f, center.y - s * 0.42f)
            lineTo(center.x, center.y - s * 0.82f)
            lineTo(center.x + s * 0.36f, center.y - s * 0.42f)
        },
        color,
        style = Stroke(1.7f, cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
}

fun DrawScope.drawBatteryMiniIcon(center: Offset, width: Float, height: Float, percent: Int, color: Color) {
    val left = center.x - width * 0.5f
    val top = center.y - height * 0.5f
    drawRoundRect(color, Offset(left, top), Size(width, height), CornerRadius(2.2f), style = Stroke(1.4f))
    drawRect(color, Offset(left + width + 1f, center.y - height * 0.22f), Size(2.2f, height * 0.44f))
    val fillFrac = (percent.coerceIn(0, 100) / 100f)
    val innerW = (width - 4f) * fillFrac
    if (innerW > 0.5f) {
        drawRoundRect(color, Offset(left + 2f, top + 2f), Size(innerW, height - 4f), CornerRadius(1.2f))
    }
}

fun trianglePath(center: Offset, size: Float, rotationDeg: Float): Path {
    val rad = rotationDeg * (PI / 180.0)
    fun pt(dx: Float, dy: Float): Offset {
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        return Offset(center.x + dx * c - dy * s, center.y + dx * s + dy * c)
    }
    return Path().apply {
        val p0 = pt(size, 0f)
        val p1 = pt(-size * 0.72f, -size * 0.78f)
        val p2 = pt(-size * 0.72f, size * 0.78f)
        moveTo(p0.x, p0.y)
        lineTo(p1.x, p1.y)
        lineTo(p2.x, p2.y)
        close()
    }
}

fun chevronPath(center: Offset, size: Float, rotationDeg: Float): Path {
    val rad = rotationDeg * (PI / 180.0)
    fun pt(dx: Float, dy: Float): Offset {
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        return Offset(center.x + dx * c - dy * s, center.y + dx * s + dy * c)
    }
    return Path().apply {
        val p0 = pt(-size * 0.45f, -size * 0.78f)
        val p1 = pt(size * 0.50f, 0f)
        val p2 = pt(-size * 0.45f, size * 0.78f)
        moveTo(p0.x, p0.y)
        lineTo(p1.x, p1.y)
        lineTo(p2.x, p2.y)
    }
}

fun lerpColor(start: Color, stop: Color, fraction: Float): Color {
    val t = fraction.coerceIn(0f, 1f)
    return Color(
        red = start.red + (stop.red - start.red) * t,
        green = start.green + (stop.green - start.green) * t,
        blue = start.blue + (stop.blue - start.blue) * t,
        alpha = start.alpha + (stop.alpha - start.alpha) * t,
    )
}

/**
 * Dedicated glowing tactile pill button for analog stick clicks:
 * L3 / R3 (PlayStation) and LS / RS (Xbox). Sinks cleanly into a dark socket on press.
 */
fun DrawScope.drawStickClickPill(
    rect: Rect,
    label: String,
    accent: Color,
    pressed: Boolean,
    textMeasurer: TextMeasurer,
    density: Density,
) {
    val cr = CornerRadius(rect.height * 0.5f)
    // Anchored recessed socket cavity
    drawRoundRect(
        color = Color(0xFF040609).copy(alpha = if (pressed) 0.92f else 0.55f),
        topLeft = Offset(rect.left - 2.5f, rect.top - 2.5f),
        size = Size(rect.width + 5f, rect.height + 5f),
        cornerRadius = CornerRadius(rect.height * 0.5f + 2.5f),
    )

    withTransform({
        if (pressed) {
            translate(left = 0f, top = 2.2f)
            scale(scaleX = 0.88f, scaleY = 0.88f, pivot = rect.center)
        }
    }) {
        if (pressed) {
            drawGlowRoundRect(rect.topLeft, rect.size, rect.height * 0.5f, accent, coreWidth = 2.0f, intensity = 1.25f)
        }
        drawRoundRect(
            brush = Brush.verticalGradient(
                colors = if (pressed) listOf(Color(0xFF0D141E), lerpColor(Color(0xFF1A2634), accent, 0.35f))
                else listOf(Color(0xFF283241), Color(0xFF171E28), Color(0xFF10151C)),
                startY = rect.top,
                endY = rect.bottom,
            ),
            topLeft = rect.topLeft,
            size = rect.size,
            cornerRadius = cr,
        )
        drawRoundRect(
            color = if (pressed) accent else accent.copy(alpha = 0.48f),
            topLeft = rect.topLeft,
            size = rect.size,
            cornerRadius = cr,
            style = Stroke(if (pressed) 2.0f else 1.3f),
        )
        drawDesignText(
            textMeasurer = textMeasurer,
            density = density,
            text = label,
            center = rect.center,
            sizeUnits = 15.5f,
            color = if (pressed) Color.White else lerpColor(accent, Color.White, 0.55f),
            weight = FontWeight.Bold,
            letterSpacingUnits = 0.8f,
        )
    }
}

/**
 * Bouton rond compact pour activer / couper le son du jeu PC -> téléphone (UDP 45802).
 * Affiche une icône haut-parleur verte lumineuse quand actif, grise barrée quand coupé.
 */
fun DrawScope.drawGameAudioToggleButton(
    center: Offset,
    radius: Float,
    active: Boolean,
    accent: Color,
) {
    val ring = if (active) GamepadPalette.StatusConnected else Color(0xFF3E485B)
    if (active) {
        drawGlowCircle(center, radius, GamepadPalette.StatusConnected, coreWidth = 1.6f, intensity = 1.15f)
    } else {
        drawCircle(Color(0xFF06080B), radius + 3f, center)
    }
    drawCircle(
        brush = Brush.verticalGradient(
            if (active) listOf(Color(0xFF142A20), Color(0xFF0B1813))
            else listOf(Color(0xFF272E3B), Color(0xFF13171F)),
        ),
        radius = radius,
        center = center,
    )
    drawCircle(
        color = if (active) ring else accent.copy(alpha = 0.35f),
        radius = radius,
        center = center,
        style = Stroke(if (active) 1.8f else 1.2f),
    )

    val fg = if (active) GamepadPalette.StatusConnected else GamepadPalette.TextSecondary
    val speaker = Path().apply {
        moveTo(center.x - 7.5f, center.y - 3.2f)
        lineTo(center.x - 3.8f, center.y - 3.2f)
        lineTo(center.x + 1.0f, center.y - 6.8f)
        lineTo(center.x + 1.0f, center.y + 6.8f)
        lineTo(center.x - 3.8f, center.y + 3.2f)
        lineTo(center.x - 7.5f, center.y + 3.2f)
        close()
    }
    drawPath(speaker, fg)
    if (active) {
        drawArc(
            color = fg,
            startAngle = -45f,
            sweepAngle = 90f,
            useCenter = false,
            topLeft = Offset(center.x - 1.5f, center.y - 4.8f),
            size = Size(8.5f, 9.6f),
            style = Stroke(1.6f, cap = StrokeCap.Round),
        )
        drawArc(
            color = fg.copy(alpha = 0.72f),
            startAngle = -45f,
            sweepAngle = 90f,
            useCenter = false,
            topLeft = Offset(center.x - 2.0f, center.y - 7.6f),
            size = Size(13.0f, 15.2f),
            style = Stroke(1.4f, cap = StrokeCap.Round),
        )
    } else {
        drawLine(
            color = GamepadPalette.DisconnectRed.copy(alpha = 0.9f),
            start = Offset(center.x + 3.2f, center.y - 4.2f),
            end = Offset(center.x + 8.5f, center.y + 4.2f),
            strokeWidth = 1.8f,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = GamepadPalette.DisconnectRed.copy(alpha = 0.9f),
            start = Offset(center.x + 8.5f, center.y - 4.2f),
            end = Offset(center.x + 3.2f, center.y + 4.2f),
            strokeWidth = 1.8f,
            cap = StrokeCap.Round,
        )
    }
}
