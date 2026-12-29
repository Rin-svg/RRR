package com.rrr.app.ui.control.gamepad

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import com.rrr.app.emulation.GamepadButton

/**
 * Shared hit-zone builder for the asymmetric Xbox layout matching drawXboxGamepad().
 */
fun buildXboxHitZones(viewport: GamepadViewport): List<HitZone> {
    val lw = viewport.wingSpread
    val rw = viewport.wingSpread

    val ltRect = Rect(36f - lw, 24f, 150f - lw, 130f)
    val lbRect = Rect(158f - lw, 24f, 268f - lw, 112f)
    val rbRect = Rect(732f + rw, 24f, 842f + rw, 112f)
    val rtRect = Rect(850f + rw, 24f, 964f + rw, 130f)

    val leftStickCenter = Offset(188f - lw * 0.85f, 224f)
    val dpadCenter = Offset(292f - lw * 0.45f, 378f)
    val rightStickCenter = Offset(708f + rw * 0.45f, 378f)

    val faceCenter = Offset(842f + rw * 0.85f, 248f)
    val faceOrbit = 77f
    val faceR = 46f // ~66 dp zone tactile, orbit 77 → ~14 dp entre bords en losange (prise à l'aveugle)

    val dockTop = 492f
    val dockBottom = 540f

    return listOf(
        // Outer = analog triggers LT/RT, inner = bumpers LB/RB
        HitZone.Trigger(isLeft = true, rect = ltRect, priority = 16),
        HitZone.RectButton(GamepadButton.LB, lbRect, priority = 16),
        HitZone.RectButton(GamepadButton.RB, rbRect, priority = 16),
        HitZone.Trigger(isLeft = false, rect = rtRect, priority = 16),

        // Asymmetric sticks & D-pad — zone tactile ~112 dp sans mordant sur X / croix
        HitZone.Stick(isLeft = true, center = leftStickCenter, radius = 78f, priority = 17),
        HitZone.Dpad(dpadCenter, outerRadius = 86f, deadRadius = 18f, priority = 15),
        HitZone.Stick(isLeft = false, center = rightStickCenter, radius = 78f, priority = 17),

        // Dedicated LS / RS stick-click buttons
        HitZone.RectButton(GamepadButton.LS, Rect(130f - lw * 0.85f - 36f, 368f, 130f - lw * 0.85f + 36f, 406f), priority = 18),
        HitZone.RectButton(GamepadButton.RS, Rect(868f + rw * 0.85f - 36f, 368f, 868f + rw * 0.85f + 36f, 406f), priority = 18),

        // ABXY face cluster
        HitZone.Button(GamepadButton.Y, Offset(faceCenter.x, faceCenter.y - faceOrbit), faceR, priority = 14),
        HitZone.Button(GamepadButton.X, Offset(faceCenter.x - faceOrbit, faceCenter.y), faceR, priority = 14),
        HitZone.Button(GamepadButton.B, Offset(faceCenter.x + faceOrbit, faceCenter.y), faceR, priority = 14),
        HitZone.Button(GamepadButton.A, Offset(faceCenter.x, faceCenter.y + faceOrbit), faceR, priority = 14),

        // Center Xbox cluster
        HitZone.Button(GamepadButton.GUIDE, Offset(500f, 146f), 40f, priority = 16),
        HitZone.Button(GamepadButton.BACK, Offset(434f, 214f), 26f, priority = 15),
        HitZone.Button(GamepadButton.START, Offset(566f, 214f), 26f, priority = 15),
        HitZone.RectButton(GamepadButton.SHARE, Rect(450f, 248f, 550f, 286f), priority = 15),
        HitZone.ToggleGameAudio(Offset(500f, 312f), 22f, priority = 18),

        // Bottom dock actions (OpenKeyboard, Personnaliser, Disconnect)
        HitZone.OpenKeyboard(Rect(176f, dockTop, 560f, dockBottom), priority = 25),
        HitZone.Customize(Rect(560f, dockTop, 706f, dockBottom), priority = 25),
        HitZone.Disconnect(Rect(706f, dockTop, 836f, dockBottom), priority = 25),
    )
}

fun DrawScope.drawXboxGamepad(
    viewport: GamepadViewport,
    state: GamepadVisualState,
    textMeasurer: TextMeasurer,
    density: Density,
    layout: GamepadLayoutConfig = GamepadLayoutConfig.EMPTY,
    geometries: Map<GamepadControlId, GamepadControlGeometry> = emptyMap(),
) {
    val lw = viewport.wingSpread
    val rw = viewport.wingSpread

    // 1. Deep graphite-black surface with subtle emerald top vignette
    drawRect(
        brush = Brush.verticalGradient(
            colors = listOf(Color(0xFF0E1313), Color(0xFF0A0D0E), Color(0xFF070909)),
            startY = viewport.designMinY,
            endY = viewport.designMaxY,
        ),
        topLeft = Offset(viewport.designMinX, viewport.designMinY),
        size = Size(viewport.designMaxX - viewport.designMinX, viewport.designMaxY - viewport.designMinY),
    )
    // Soft ambient emerald wash radiating behind the Xbox Guide button
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(GamepadPalette.XboxGreen.copy(alpha = 0.14f), Color.Transparent),
            center = Offset(500f, 150f),
            radius = 280f,
        ),
        radius = 280f,
        center = Offset(500f, 150f),
    )

    // 2. Wide top status pill
    drawXboxTopStatusPill(state, textMeasurer, density)

    // 3. Curved emerald-glowing LT / LB / RB / RT shoulder triggers
    drawEditableControl(GamepadControlId.L2, geometries, layout) {
        drawShoulderButton(
            path = xboxOuterTriggerLeft(lw),
            bounds = Rect(36f - lw, 26f, 148f - lw, 126f),
            label = "LT",
            textMeasurer = textMeasurer,
            density = density,
            glowColor = GamepadPalette.XboxTeal,
            rimHighlight = Color(0xFF8BF5D6),
            labelColor = Color(0xFFD8E6E3),
            pressAmount = state.leftTrigger,
            isXboxBottomGlow = true,
            labelOffset = Offset(-4f, -10f),
        )
    }
    drawEditableControl(GamepadControlId.L1, geometries, layout) {
        drawShoulderButton(
            path = xboxInnerTriggerLeft(lw),
            bounds = Rect(158f - lw, 26f, 266f - lw, 108f),
            label = "LB",
            textMeasurer = textMeasurer,
            density = density,
            glowColor = GamepadPalette.XboxTeal,
            rimHighlight = Color(0xFF8BF5D6),
            labelColor = Color(0xFFD8E6E3),
            pressAmount = if (GamepadButton.LB in state.heldButtons) 1f else 0f,
            isXboxBottomGlow = true,
            labelOffset = Offset(0f, -4f),
        )
    }
    drawEditableControl(GamepadControlId.R1, geometries, layout) {
        drawShoulderButton(
            path = xboxInnerTriggerRight(rw),
            bounds = Rect(734f + rw, 26f, 842f + rw, 108f),
            label = "RB",
            textMeasurer = textMeasurer,
            density = density,
            glowColor = GamepadPalette.XboxTeal,
            rimHighlight = Color(0xFF8BF5D6),
            labelColor = Color(0xFFD8E6E3),
            pressAmount = if (GamepadButton.RB in state.heldButtons) 1f else 0f,
            isXboxBottomGlow = true,
            labelOffset = Offset(0f, -4f),
        )
    }
    drawEditableControl(GamepadControlId.R2, geometries, layout) {
        drawShoulderButton(
            path = xboxOuterTriggerRight(rw),
            bounds = Rect(852f + rw, 26f, 964f + rw, 126f),
            label = "RT",
            textMeasurer = textMeasurer,
            density = density,
            glowColor = GamepadPalette.XboxTeal,
            rimHighlight = Color(0xFF8BF5D6),
            labelColor = Color(0xFFD8E6E3),
            pressAmount = state.rightTrigger,
            isXboxBottomGlow = true,
            labelOffset = Offset(4f, -10f),
        )
    }

    // 4. Center upper cluster: Xbox Guide Orb, View, Menu, SHARE pill
    drawXboxGuideOrb(
        center = Offset(500f, 146f),
        radius = 33f,
        pressed = GamepadButton.GUIDE in state.heldButtons,
    )

    drawXboxSmallCircleButton(
        center = Offset(434f, 214f),
        radius = 20f,
        pressed = GamepadButton.BACK in state.heldButtons,
    ) { c, col -> drawViewIcon(c, 18f, col) }

    drawXboxSmallCircleButton(
        center = Offset(566f, 214f),
        radius = 20f,
        pressed = GamepadButton.START in state.heldButtons,
    ) { c, col -> drawMenuIcon(c, 18f, col) }

    // SHARE pill button
    val shareRect = Rect(456f, 250f, 544f, 282f)
    val sharePressed = GamepadButton.SHARE in state.heldButtons
    if (sharePressed) {
        drawGlowRoundRect(shareRect.topLeft, shareRect.size, 16f, GamepadPalette.XboxTeal, coreWidth = 1.6f, intensity = 1.2f)
    }
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = if (sharePressed) listOf(Color(0xFF28423B), Color(0xFF162420))
            else listOf(Color(0xFF22282A), Color(0xFF131718)),
        ),
        topLeft = shareRect.topLeft,
        size = shareRect.size,
        cornerRadius = CornerRadius(16f),
    )
    drawRoundRect(
        color = if (sharePressed) GamepadPalette.XboxTeal else Color(0xFF3E4A4B),
        topLeft = shareRect.topLeft,
        size = shareRect.size,
        cornerRadius = CornerRadius(16f),
        style = Stroke(1.3f),
    )
    val shareTextColor = if (sharePressed) Color.White else Color(0xFFD0DBD9)
    drawShareIcon(Offset(476f, shareRect.center.y), 14f, shareTextColor)
    drawDesignText(
        textMeasurer, density,
        text = "SHARE",
        center = Offset(510f, shareRect.center.y),
        sizeUnits = 12.2f,
        color = shareTextColor,
        weight = FontWeight.SemiBold,
        letterSpacingUnits = 0.6f,
    )

    // 5. Lower-center telemetry capsule pill + audio jeu PC toggle
    drawGameAudioToggleButton(
        center = Offset(500f, 312f),
        radius = 18f,
        active = state.gameAudioActive,
        accent = GamepadPalette.XboxTeal,
    )
    val midPill = Rect(392f, 340f, 608f, 376f)
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFF181D1F), Color(0xFF101415))),
        topLeft = midPill.topLeft,
        size = midPill.size,
        cornerRadius = CornerRadius(10f),
    )
    drawRoundRect(
        color = Color(0xFF364242),
        topLeft = midPill.topLeft,
        size = midPill.size,
        cornerRadius = CornerRadius(10f),
        style = Stroke(1.2f),
    )
    val batStr = if (state.batteryPercent >= 0) "${state.batteryPercent}%" else "—%"
    drawDesignText(
        textMeasurer, density,
        text = "$batStr · ${state.modeLabel}/${state.linkLabel} · LOW LATENCY",
        center = midPill.center,
        sizeUnits = 10.6f,
        color = Color(0xFFB4C3C0),
        weight = FontWeight.Medium,
    )

    // 6. Asymmetric Left Analog Stick (upper-left) with teal tick ring & cardinal pips
    drawEditableControl(GamepadControlId.LEFT_STICK, geometries, layout) {
        drawAnalogStick(
            center = Offset(188f - lw * 0.85f, 224f),
            outerRadius = 78f,
            stickValue = state.leftStick,
            ringColor = GamepadPalette.XboxRing,
            ringInnerHighlight = Color(0xFFA0F0E4),
            centerDotColor = Color(0xFF7AF2E2),
            isXboxStyle = true,
            clicked = GamepadButton.LS in state.heldButtons,
        )
    }

    // 7. Asymmetric Xbox D-Pad (lower-left) with emerald underglow & bevelled plus-cross
    drawEditableControl(GamepadControlId.DPAD, geometries, layout) {
        drawXboxDpad(
            center = Offset(292f - lw * 0.45f, 378f),
            outerRadius = 78f,
            held = state.heldButtons,
        )
    }

    // 8. Asymmetric Right Analog Stick (lower-right)
    drawEditableControl(GamepadControlId.RIGHT_STICK, geometries, layout) {
        drawAnalogStick(
            center = Offset(708f + rw * 0.45f, 378f),
            outerRadius = 78f,
            stickValue = state.rightStick,
            ringColor = GamepadPalette.XboxRing,
            ringInnerHighlight = Color(0xFFA0F0E4),
            centerDotColor = Color(0xFF7AF2E2),
            isXboxStyle = true,
            clicked = GamepadButton.RS in state.heldButtons,
        )
    }

    // 9. Dedicated LS / RS analog click buttons
    drawEditableControl(GamepadControlId.L3, geometries, layout) {
        drawStickClickPill(
            rect = Rect(130f - lw * 0.85f - 34f, 370f, 130f - lw * 0.85f + 34f, 404f),
            label = "LS",
            accent = GamepadPalette.XboxTeal,
            pressed = GamepadButton.LS in state.heldButtons,
            textMeasurer = textMeasurer,
            density = density,
        )
    }
    drawEditableControl(GamepadControlId.R3, geometries, layout) {
        drawStickClickPill(
            rect = Rect(868f + rw * 0.85f - 34f, 370f, 868f + rw * 0.85f + 34f, 404f),
            label = "RS",
            accent = GamepadPalette.XboxGreen,
            pressed = GamepadButton.RS in state.heldButtons,
            textMeasurer = textMeasurer,
            density = density,
        )
    }

    // 10. ABXY Neon Action Buttons (upper-right) — 65 dp visuels, orbit 77 (~14 dp entre bords)
    val faceCenter = Offset(842f + rw * 0.85f, 248f)
    val orbit = 77f
    val faceR = 45f
    val faceList = listOf(
        Triple(GamepadButton.Y, Offset(faceCenter.x, faceCenter.y - orbit), "Y" to GamepadPalette.XboxY),
        Triple(GamepadButton.X, Offset(faceCenter.x - orbit, faceCenter.y), "X" to GamepadPalette.XboxX),
        Triple(GamepadButton.B, Offset(faceCenter.x + orbit, faceCenter.y), "B" to GamepadPalette.XboxB),
        Triple(GamepadButton.A, Offset(faceCenter.x, faceCenter.y + orbit), "A" to GamepadPalette.XboxA),
    )
    drawEditableControl(GamepadControlId.FACE_CLUSTER, geometries, layout) {
        faceList.forEach { (btn, pos, meta) ->
            val (glyph, color) = meta
            drawNeonFaceButton(
                pos, faceR, color,
                pressed = btn in state.heldButtons,
            ) { c, _, symColor ->
                drawDesignText(
                    textMeasurer, density,
                    text = glyph,
                    center = c,
                    sizeUnits = 30f,
                    color = symColor,
                    weight = FontWeight.Bold,
                )
            }
        }
    }

    // 10. Bottom chamfered telemetry dock
    drawXboxBottomDock(viewport, state, textMeasurer, density)
}

private fun DrawScope.drawXboxTopStatusPill(
    state: GamepadVisualState,
    textMeasurer: TextMeasurer,
    density: Density,
) {
    val rect = Rect(242f, 24f, 758f, 74f)
    drawRoundRect(
        color = Color.Black.copy(alpha = 0.52f),
        topLeft = Offset(rect.left, rect.top + 5f),
        size = rect.size,
        cornerRadius = CornerRadius(25f),
    )
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFF1A1F20), Color(0xFF111516))),
        topLeft = rect.topLeft,
        size = rect.size,
        cornerRadius = CornerRadius(25f),
    )
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.16f), Color(0xFF283231))),
        topLeft = rect.topLeft,
        size = rect.size,
        cornerRadius = CornerRadius(25f),
        style = Stroke(1.3f),
    )

    val statusColor = when {
        state.isDemoMode -> GamepadPalette.StatusConnecting
        state.txPulse -> Color.White
        state.connected -> GamepadPalette.StatusConnected
        else -> GamepadPalette.StatusConnecting
    }
    drawCircle(statusColor.copy(alpha = if (state.txPulse) 0.55f else 0.35f), if (state.txPulse) 10f else 8f, Offset(268f, rect.center.y))
    drawCircle(statusColor, 4.4f, Offset(268f, rect.center.y))

    val targetLabel = state.targetName.take(14)
    val targetX = 282f
    val targetSize = 15.0f
    drawDesignText(
        textMeasurer, density,
        text = targetLabel,
        center = Offset(targetX, rect.center.y),
        sizeUnits = targetSize,
        color = GamepadPalette.TextPrimary,
        weight = FontWeight.Bold,
        anchorStart = true,
    )
    val targetW = measureDesignTextWidth(textMeasurer, density, targetLabel, targetSize, FontWeight.Bold)

    val statusWord = when {
        state.isDemoMode -> "APERÇU"
        state.reconnecting -> "Reconnexion…"
        state.connected -> "CONNECTED"
        else -> "CONNECTING"
    }
    drawDesignText(
        textMeasurer, density,
        text = "$statusWord · ${state.modeLabel} · ${state.linkLabel} (${state.latencyText})",
        center = Offset((targetX + targetW + 18f).coerceAtMost(430f), rect.center.y),
        sizeUnits = 11.4f,
        color = if (state.isDemoMode) GamepadPalette.StatusConnecting else GamepadPalette.TextSecondary,
        weight = FontWeight.Medium,
        anchorStart = true,
    )

    // Green-outlined XBOX badge
    val badge = Rect(682f, 37f, 742f, 61f)
    drawRoundRect(
        color = Color(0xFF10241A),
        topLeft = badge.topLeft,
        size = badge.size,
        cornerRadius = CornerRadius(12f),
    )
    drawRoundRect(
        color = GamepadPalette.XboxGreen.copy(alpha = 0.78f),
        topLeft = badge.topLeft,
        size = badge.size,
        cornerRadius = CornerRadius(12f),
        style = Stroke(1.2f),
    )
    drawDesignText(
        textMeasurer, density,
        text = "XBOX",
        center = badge.center,
        sizeUnits = 10.6f,
        color = GamepadPalette.XboxGreen,
        weight = FontWeight.Bold,
        letterSpacingUnits = 0.6f,
    )
}

private fun DrawScope.drawXboxSmallCircleButton(
    center: Offset,
    radius: Float,
    pressed: Boolean,
    drawIcon: DrawScope.(Offset, Color) -> Unit,
) {
    if (pressed) {
        drawGlowCircle(center, radius, GamepadPalette.XboxTeal, coreWidth = 1.6f, intensity = 1.15f)
    }
    drawCircle(Color(0xFF060808), radius + 4f, center)
    drawCircle(
        brush = Brush.verticalGradient(listOf(Color(0xFF282E30), Color(0xFF141819))),
        radius = radius,
        center = center,
    )
    drawCircle(
        color = if (pressed) GamepadPalette.XboxTeal else Color(0xFF434E4F),
        radius = radius,
        center = center,
        style = Stroke(1.3f),
    )
    drawIcon(center, if (pressed) Color.White else Color(0xFFC8D4D2))
}

private fun DrawScope.drawXboxDpad(
    center: Offset,
    outerRadius: Float,
    held: Set<GamepadButton>,
) {
    // Soft emerald underglow beneath the recessed saucer
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(Color.Transparent, GamepadPalette.XboxGreen.copy(alpha = 0.24f), Color.Transparent),
            center = Offset(center.x, center.y + 8f),
            radius = outerRadius * 1.32f,
        ),
        radius = outerRadius * 1.32f,
        center = Offset(center.x, center.y + 8f),
    )

    // Circular dark dish
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(Color(0xFF161B1B), Color(0xFF0F1313), Color(0xFF202828)),
            center = center,
            radius = outerRadius,
        ),
        radius = outerRadius,
        center = center,
    )
    drawCircle(
        brush = Brush.verticalGradient(listOf(Color(0xFF3E4B4A), Color(0xFF1E2A27))),
        radius = outerRadius,
        center = center,
        style = Stroke(1.8f),
    )

    // Unified bevelled 4-way plus cross
    val armLen = outerRadius * 0.80f
    val halfArm = outerRadius * 0.28f
    val cr = 10f
    val crossPath = Path().apply {
        // Start top-left of top arm, trace clockwise
        moveTo(center.x - halfArm, center.y - armLen + cr)
        quadraticTo(center.x - halfArm, center.y - armLen, center.x - halfArm + cr, center.y - armLen)
        lineTo(center.x + halfArm - cr, center.y - armLen)
        quadraticTo(center.x + halfArm, center.y - armLen, center.x + halfArm, center.y - armLen + cr)
        lineTo(center.x + halfArm, center.y - halfArm)
        lineTo(center.x + armLen - cr, center.y - halfArm)
        quadraticTo(center.x + armLen, center.y - halfArm, center.x + armLen, center.y - halfArm + cr)
        lineTo(center.x + armLen, center.y + halfArm - cr)
        quadraticTo(center.x + armLen, center.y + halfArm, center.x + armLen - cr, center.y + halfArm)
        lineTo(center.x + halfArm, center.y + halfArm)
        lineTo(center.x + halfArm, center.y + armLen - cr)
        quadraticTo(center.x + halfArm, center.y + armLen, center.x + halfArm - cr, center.y + armLen)
        lineTo(center.x - halfArm + cr, center.y + armLen)
        quadraticTo(center.x - halfArm, center.y + armLen, center.x - halfArm, center.y + armLen - cr)
        lineTo(center.x - halfArm, center.y + halfArm)
        lineTo(center.x - armLen + cr, center.y + halfArm)
        quadraticTo(center.x - armLen, center.y + halfArm, center.x - armLen, center.y + halfArm - cr)
        lineTo(center.x - armLen, center.y - halfArm + cr)
        quadraticTo(center.x - armLen, center.y - halfArm, center.x - armLen + cr, center.y - halfArm)
        lineTo(center.x - halfArm, center.y - halfArm)
        close()
    }

    drawPath(crossPath, Color.Black.copy(alpha = 0.7f), style = Stroke(6f, join = StrokeJoin.Round))
    drawPath(
        path = crossPath,
        brush = Brush.verticalGradient(
            colors = listOf(Color(0xFF333B3D), Color(0xFF1E2425), Color(0xFF141819)),
            startY = center.y - armLen,
            endY = center.y + armLen,
        ),
    )
    drawPath(crossPath, Color.White.copy(alpha = 0.16f), style = Stroke(1.3f, join = StrokeJoin.Round))

    // Active directional arm highlight & crisp chevron arrows
    val chevronDist = outerRadius * 0.56f
    val chevrons = listOf(
        Triple(GamepadButton.DPAD_UP, Offset(center.x, center.y - chevronDist), -90f),
        Triple(GamepadButton.DPAD_DOWN, Offset(center.x, center.y + chevronDist), 90f),
        Triple(GamepadButton.DPAD_LEFT, Offset(center.x - chevronDist, center.y), 180f),
        Triple(GamepadButton.DPAD_RIGHT, Offset(center.x + chevronDist, center.y), 0f),
    )
    chevrons.forEach { (btn, pos, deg) ->
        val pressed = btn in held
        withTransform({
            if (pressed) {
                translate(left = 0f, top = 1.8f)
                scale(scaleX = 0.88f, scaleY = 0.88f, pivot = pos)
            }
        }) {
            if (pressed) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(GamepadPalette.XboxGreen.copy(alpha = 0.42f), Color.Transparent),
                        center = pos,
                        radius = 22f,
                    ),
                    radius = 22f,
                    center = pos,
                )
            }
            val cp = chevronPath(pos, 10f, deg)
            if (pressed) drawGlowPath(cp, GamepadPalette.XboxGreen, coreWidth = 2.0f, intensity = 1.15f)
            drawPath(cp, if (pressed) Color.White else Color(0xFFB5C4C1), style = Stroke(2.2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

private fun DrawScope.drawXboxBottomDock(
    viewport: GamepadViewport,
    state: GamepadVisualState,
    textMeasurer: TextMeasurer,
    density: Density,
) {
    val dockLeft = 158f
    val dockRight = 842f
    val dockTop = 490f
    val dockBottom = viewport.designMaxY + 4f

    val dockPath = Path().apply {
        moveTo(dockLeft, dockBottom)
        lineTo(dockLeft + 22f, dockTop)
        lineTo(dockRight - 22f, dockTop)
        lineTo(dockRight, dockBottom)
        close()
    }
    drawPath(
        path = dockPath,
        brush = Brush.verticalGradient(listOf(Color(0xFF191D1E), Color(0xFF0E1112)), startY = dockTop, endY = dockTop + 50f),
    )
    drawPath(dockPath, Color(0xFF323C3C), style = Stroke(1.2f))

    val cy = dockTop + 25f
    val fontSize = 11.8f
    val batText = if (state.batteryPercent >= 0) "${state.batteryPercent}%" else "—%"

    drawDesignText(
        textMeasurer, density,
        text = "INPUT: XINPUT",
        center = Offset(238f, cy),
        sizeUnits = fontSize,
        color = GamepadPalette.TextSecondary,
        weight = FontWeight.Medium,
    )
    drawLine(Color(0xFF344040), Offset(298f, dockTop + 13f), Offset(298f, dockTop + 37f), 1.1f)

    drawBatteryMiniIcon(Offset(320f, cy), 16f, 9f, state.batteryPercent.coerceAtLeast(0), GamepadPalette.XboxGreen)
    drawDesignText(
        textMeasurer, density,
        text = "BATTERY: $batText",
        center = Offset(374f, cy),
        sizeUnits = fontSize,
        color = GamepadPalette.TextPrimary.copy(alpha = 0.88f),
        weight = FontWeight.Medium,
    )
    drawLine(Color(0xFF344040), Offset(432f, dockTop + 13f), Offset(432f, dockTop + 37f), 1.1f)

    drawDesignText(
        textMeasurer, density,
        text = "LATENCY: ${state.latencyText}",
        center = Offset(494f, cy),
        sizeUnits = fontSize,
        color = GamepadPalette.TextPrimary.copy(alpha = 0.88f),
        weight = FontWeight.Medium,
    )
    drawLine(Color(0xFF344040), Offset(558f, dockTop + 13f), Offset(558f, dockTop + 37f), 1.1f)

    val custRect = Rect(572f, dockTop + 10f, 694f, dockTop + 40f)
    drawRoundRect(
        color = if (state.customizeZonePressed) Color(0xFF1A433B) else Color(0xFF102421),
        topLeft = custRect.topLeft,
        size = custRect.size,
        cornerRadius = CornerRadius(15f),
    )
    drawRoundRect(
        color = if (state.customizeZonePressed) GamepadPalette.XboxGreen else GamepadPalette.XboxTeal.copy(alpha = 0.72f),
        topLeft = custRect.topLeft,
        size = custRect.size,
        cornerRadius = CornerRadius(15f),
        style = Stroke(1.1f),
    )
    drawDesignText(
        textMeasurer, density,
        text = "Personnaliser",
        center = custRect.center,
        sizeUnits = 11.4f,
        color = if (state.customizeZonePressed) Color.White else GamepadPalette.XboxTeal,
        weight = FontWeight.SemiBold,
    )
    drawLine(Color(0xFF344040), Offset(708f, dockTop + 13f), Offset(708f, dockTop + 37f), 1.1f)

    drawDesignText(
        textMeasurer, density,
        text = "DISCONNECT",
        center = Offset(766f, cy),
        sizeUnits = fontSize,
        color = if (state.disconnectZonePressed) Color(0xFFFF8282) else GamepadPalette.DisconnectRed,
        weight = FontWeight.SemiBold,
    )
}

// ─────────────────────────────────────────────────────────────────────────────
// Sculpted Xbox Trigger Shapes
// ─────────────────────────────────────────────────────────────────────────────

private fun xboxOuterTriggerLeft(lw: Float) = Path().apply {
    moveTo(36f - lw, 48f)
    cubicTo(36f - lw, 30f, 48f - lw, 26f, 66f - lw, 26f)
    lineTo(132f - lw, 26f)
    cubicTo(144f - lw, 26f, 148f - lw, 32f, 148f - lw, 44f)
    lineTo(148f - lw, 76f)
    cubicTo(148f - lw, 90f, 138f - lw, 96f, 122f - lw, 98f)
    cubicTo(94f - lw, 102f, 70f - lw, 114f, 52f - lw, 126f)
    cubicTo(40f - lw, 132f, 36f - lw, 122f, 36f - lw, 106f)
    close()
}

private fun xboxInnerTriggerLeft(lw: Float) = Path().apply {
    moveTo(158f - lw, 40f)
    cubicTo(158f - lw, 30f, 166f - lw, 26f, 178f - lw, 26f)
    lineTo(250f - lw, 26f)
    cubicTo(262f - lw, 26f, 268f - lw, 34f, 264f - lw, 48f)
    lineTo(254f - lw, 84f)
    cubicTo(248f - lw, 98f, 236f - lw, 106f, 218f - lw, 106f)
    lineTo(174f - lw, 104f)
    cubicTo(162f - lw, 102f, 158f - lw, 94f, 158f - lw, 82f)
    close()
}

private fun xboxInnerTriggerRight(rw: Float) = Path().apply {
    moveTo(842f + rw, 40f)
    cubicTo(842f + rw, 30f, 834f + rw, 26f, 822f + rw, 26f)
    lineTo(750f + rw, 26f)
    cubicTo(738f + rw, 26f, 732f + rw, 34f, 736f + rw, 48f)
    lineTo(746f + rw, 84f)
    cubicTo(752f + rw, 98f, 764f + rw, 106f, 782f + rw, 106f)
    lineTo(826f + rw, 104f)
    cubicTo(838f + rw, 102f, 842f + rw, 94f, 842f + rw, 82f)
    close()
}

private fun xboxOuterTriggerRight(rw: Float) = Path().apply {
    moveTo(964f + rw, 48f)
    cubicTo(964f + rw, 30f, 952f + rw, 26f, 934f + rw, 26f)
    lineTo(868f + rw, 26f)
    cubicTo(856f + rw, 26f, 852f + rw, 32f, 852f + rw, 44f)
    lineTo(852f + rw, 76f)
    cubicTo(852f + rw, 90f, 862f + rw, 96f, 878f + rw, 98f)
    cubicTo(906f + rw, 102f, 930f + rw, 114f, 948f + rw, 126f)
    cubicTo(960f + rw, 132f, 964f + rw, 122f, 964f + rw, 106f)
    close()
}
