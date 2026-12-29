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
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import com.rrr.app.compatibility.Mode
import com.rrr.app.emulation.GamepadButton

/**
 * Shared hit-zone builder for PS4 (DualShock 4) and PS5 (DualSense) using the exact
 * same responsive wingSpread coordinate formulas as the renderers.
 */
fun buildPlayStationHitZones(
    viewport: GamepadViewport,
    isPs5: Boolean,
): List<HitZone> {
    val lw = viewport.wingSpread
    val rw = viewport.wingSpread

    val l2Rect = if (isPs5) Rect(46f - lw, 42f, 160f - lw, 140f) else Rect(52f - lw, 44f, 162f - lw, 142f)
    val l1Rect = if (isPs5) Rect(168f - lw, 42f, 290f - lw, 122f) else Rect(170f - lw, 44f, 282f - lw, 126f)
    val r1Rect = if (isPs5) Rect(710f + rw, 42f, 832f + rw, 122f) else Rect(718f + rw, 44f, 830f + rw, 126f)
    val r2Rect = if (isPs5) Rect(840f + rw, 42f, 954f + rw, 140f) else Rect(838f + rw, 44f, 948f + rw, 142f)

    val dpadCenter = Offset(if (isPs5) 166f - lw else 160f - lw, if (isPs5) 280f else 284f)
    val dpadR = if (isPs5) 98f else 102f

    // Losange agrandi au niveau de l'Arcade (rayon 50) pour un confort maximal au pouce,
    // tout en gardant des marges nettes avec R2, R3, OPTIONS et le stick droit.
    val faceCenter = Offset(846f + rw, 286f)
    val faceOrbit = 82f
    val faceR = 50f

    val leftStickCenter = Offset(if (isPs5) 326f else 318f, if (isPs5) 392f else 394f)
    val rightStickCenter = Offset(if (isPs5) 674f else 682f, if (isPs5) 392f else 394f)
    // Zone tactile ~112 dp : reste confortable tout en évitant tout chevauchement avec
    // la croix (D-pad), Carré (X) et MUTE, dont les appuis étaient volés par la priorité stick.
    val stickR = 78f

    val l3Rect = Rect(dpadCenter.x - 36f, 434f, dpadCenter.x + 36f, 470f)
    val r3CenterX = if (isPs5) 834f + rw else 840f + rw
    val r3Rect = Rect(r3CenterX - 36f, 434f, r3CenterX + 36f, 470f)

    val touchpadRect = if (isPs5) Rect(336f, 146f, 664f, 306f) else Rect(342f, 152f, 658f, 308f)

    val dockTop = 488f
    val dockBottom = 540f

    return listOf(
        // Triggers / bumpers — symmetrically mirrored: outer = L2/R2, inner = L1/R1
        HitZone.Trigger(isLeft = true, rect = l2Rect, priority = 16),
        HitZone.RectButton(GamepadButton.LB, l1Rect, priority = 16),
        HitZone.RectButton(GamepadButton.RB, r1Rect, priority = 16),
        HitZone.Trigger(isLeft = false, rect = r2Rect, priority = 16),

        // Dedicated L3 / R3 stick-click buttons
        HitZone.RectButton(GamepadButton.LS, l3Rect, priority = 18),
        HitZone.RectButton(GamepadButton.RS, r3Rect, priority = 18),

        // D-Pad (single multi-direction zone supports smooth thumb sliding!)
        HitZone.Dpad(dpadCenter, outerRadius = dpadR, deadRadius = 20f, priority = 15),

        // Face buttons (Triangle=Y, Square=X, Circle=B, Cross=A)
        HitZone.Button(GamepadButton.Y, Offset(faceCenter.x, faceCenter.y - faceOrbit), faceR, priority = 14),
        HitZone.Button(GamepadButton.X, Offset(faceCenter.x - faceOrbit, faceCenter.y), faceR, priority = 14),
        HitZone.Button(GamepadButton.B, Offset(faceCenter.x + faceOrbit, faceCenter.y), faceR, priority = 14),
        HitZone.Button(GamepadButton.A, Offset(faceCenter.x, faceCenter.y + faceOrbit), faceR, priority = 14),

        // Analog sticks
        HitZone.Stick(isLeft = true, center = leftStickCenter, radius = stickR, priority = 17),
        HitZone.Stick(isLeft = false, center = rightStickCenter, radius = stickR, priority = 17),

        // System & center controls
        HitZone.Button(GamepadButton.BACK, Offset(302f, 208f), 28f, priority = 13),
        HitZone.Button(GamepadButton.START, Offset(698f, 208f), 28f, priority = 13),
        HitZone.RectButton(GamepadButton.TOUCHPAD, touchpadRect, priority = 11),
        HitZone.Button(GamepadButton.GUIDE, Offset(500f, if (isPs5) 390f else 398f), 36f, priority = 16),
        HitZone.Button(GamepadButton.MUTE, Offset(if (isPs5) 439f else 430f, if (isPs5) 390f else 402f), 24f, priority = 15),
        *(if (!isPs5) arrayOf(HitZone.Button(GamepadButton.TOUCHPAD, Offset(570f, 402f), 24f, priority = 15)) else emptyArray()),
        HitZone.ToggleGameAudio(Offset(500f, 340f), 22f, priority = 18),

        // Bottom telemetry dock interactive buttons
        HitZone.OpenKeyboard(Rect(298f, dockTop, 434f, dockBottom), priority = 25),
        HitZone.TogglePcMode(Rect(434f, dockTop, 646f, dockBottom), priority = 25),
        HitZone.Customize(Rect(646f, dockTop, 774f, dockBottom), priority = 25),
        HitZone.Disconnect(Rect(774f, dockTop, 892f, dockBottom), priority = 25),
    )
}

// ─────────────────────────────────────────────────────────────────────────────
// PS4 — DualShock 4 Renderer
// ─────────────────────────────────────────────────────────────────────────────

fun DrawScope.drawPs4Gamepad(
    viewport: GamepadViewport,
    state: GamepadVisualState,
    mode: Mode,
    textMeasurer: TextMeasurer,
    density: Density,
    layout: GamepadLayoutConfig = GamepadLayoutConfig.EMPTY,
    geometries: Map<GamepadControlId, GamepadControlGeometry> = emptyMap(),
) {
    val lw = viewport.wingSpread
    val rw = viewport.wingSpread

    // 1. Deep obsidian background + subtle radial ambient pools
    drawRect(
        brush = Brush.verticalGradient(
            colors = listOf(Color(0xFF0E1117), Color(0xFF0B0E14), Color(0xFF07090D)),
            startY = viewport.designMinY,
            endY = viewport.designMaxY,
        ),
        topLeft = Offset(viewport.designMinX, viewport.designMinY),
        size = Size(viewport.designMaxX - viewport.designMinX, viewport.designMaxY - viewport.designMinY),
    )
    // Very faint cool sheen over upper center
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(Color(0xFF1A2638).copy(alpha = 0.28f), Color.Transparent),
            center = Offset(500f, 190f),
            radius = 480f,
        ),
        radius = 480f,
        center = Offset(500f, 190f),
    )

    // 2. Sculpted dark matte console bridge behind SHARE / Touchpad / OPTIONS
    val bridgePath = Path().apply {
        moveTo(260f, 200f)
        cubicTo(260f, 160f, 282f, 146f, 318f, 146f)
        lineTo(682f, 146f)
        cubicTo(718f, 146f, 740f, 160f, 740f, 200f)
        lineTo(740f, 294f)
        cubicTo(740f, 316f, 718f, 326f, 682f, 326f)
        lineTo(318f, 326f)
        cubicTo(282f, 326f, 260f, 316f, 260f, 294f)
        close()
    }
    drawPath(
        path = bridgePath,
        brush = Brush.verticalGradient(
            colors = listOf(Color(0xFF1A202B), Color(0xFF12161E), Color(0xFF0C0F14)),
            startY = 146f,
            endY = 326f,
        ),
    )
    drawPath(
        path = bridgePath,
        brush = Brush.verticalGradient(
            colors = listOf(Color.White.copy(alpha = 0.10f), Color.Transparent, Color.Black.copy(alpha = 0.45f)),
            startY = 146f,
            endY = 326f,
        ),
        style = Stroke(1.6f),
    )

    // 3. Top center floating status pill
    drawPs4TopStatusPill(state, mode, textMeasurer, density)

    // 4. Curved shoulder triggers — symmetrically mirrored: L2 (outer) / L1 (inner) ↔ R1 (inner) / R2 (outer)
    val l2Path = ps4OuterTriggerLeft(lw)
    val l1Path = ps4InnerTriggerLeft(lw)
    val r1Path = ps4InnerTriggerRight(rw)
    val r2Path = ps4OuterTriggerRight(rw)

    drawEditableControl(GamepadControlId.L2, geometries, layout) {
        drawShoulderButton(
            path = l2Path,
            bounds = Rect(52f - lw, 46f, 158f - lw, 144f),
            label = "L2",
            textMeasurer = textMeasurer,
            density = density,
            glowColor = GamepadPalette.Ps4Cyan,
            rimHighlight = Color(0xFF9EE8FF),
            labelColor = Color(0xFFCDE9F5),
            pressAmount = state.leftTrigger,
            labelOffset = Offset(6f, -8f),
        )
    }
    drawEditableControl(GamepadControlId.L1, geometries, layout) {
        drawShoulderButton(
            path = l1Path,
            bounds = Rect(170f - lw, 46f, 278f - lw, 122f),
            label = "L1",
            textMeasurer = textMeasurer,
            density = density,
            glowColor = GamepadPalette.Ps4Blue,
            rimHighlight = Color(0xFF8CC4FF),
            labelColor = Color(0xFFCDE0F8),
            pressAmount = if (GamepadButton.LB in state.heldButtons) 1f else 0f,
            labelOffset = Offset(0f, -2f),
        )
    }
    drawEditableControl(GamepadControlId.R1, geometries, layout) {
        drawShoulderButton(
            path = r1Path,
            bounds = Rect(722f + rw, 46f, 830f + rw, 122f),
            label = "R1",
            textMeasurer = textMeasurer,
            density = density,
            glowColor = GamepadPalette.Ps4Blue,
            rimHighlight = Color(0xFF8CC4FF),
            labelColor = Color(0xFFCDE0F8),
            pressAmount = if (GamepadButton.RB in state.heldButtons) 1f else 0f,
            labelOffset = Offset(0f, -2f),
        )
    }
    drawEditableControl(GamepadControlId.R2, geometries, layout) {
        drawShoulderButton(
            path = r2Path,
            bounds = Rect(842f + rw, 46f, 948f + rw, 144f),
            label = "R2",
            textMeasurer = textMeasurer,
            density = density,
            glowColor = GamepadPalette.Ps4Cyan,
            rimHighlight = Color(0xFF9EE8FF),
            labelColor = Color(0xFFCDE9F5),
            pressAmount = state.rightTrigger,
            labelOffset = Offset(-6f, -8f),
        )
    }

    // 5. SHARE & OPTIONS vertical capsule buttons
    drawConsolePillButton(
        center = Offset(302f, 208f),
        width = 21f,
        height = 42f,
        rotationDeg = 0f,
        pressed = GamepadButton.BACK in state.heldButtons,
        accent = GamepadPalette.Ps4Cyan,
        label = "SHARE",
        labelY = 248f,
        textMeasurer = textMeasurer,
        density = density,
    )
    drawConsolePillButton(
        center = Offset(698f, 208f),
        width = 21f,
        height = 42f,
        rotationDeg = 0f,
        pressed = GamepadButton.START in state.heldButtons,
        accent = GamepadPalette.Ps4Cyan,
        label = "OPTIONS",
        labelY = 248f,
        textMeasurer = textMeasurer,
        density = density,
    )

    // 6. Central dotted DualShock 4 Touchpad with signature glowing cyan top lightbar
    drawPs4Touchpad(
        rect = Rect(342f, 152f, 658f, 308f),
        pressed = GamepadButton.TOUCHPAD in state.heldButtons,
    )

    // 7. Left circular D-Pad with bright cyan outer ring + filled cyan triangles
    drawEditableControl(GamepadControlId.DPAD, geometries, layout) {
        drawPlayStationDpad(
            center = Offset(160f - lw, 284f),
            outerRadius = 100f,
            held = state.heldButtons,
            isPs5 = false,
        )
    }

    // 8. Right neon PlayStation action buttons (△ ○ ✕ □) — grands boutons style Arcade (r=48 visuel / 50 tactile, orbite 82)
    drawEditableControl(GamepadControlId.FACE_CLUSTER, geometries, layout) {
        drawPlayStationFaceCluster(
            center = Offset(846f + rw, 286f),
            orbitRadius = 82f,
            buttonRadius = 48f,
            held = state.heldButtons,
        )
    }

    // 9. Symmetrical analog sticks (Left blue ring, Right cyan ring) — base 116 dp
    drawEditableControl(GamepadControlId.LEFT_STICK, geometries, layout) {
        drawAnalogStick(
            center = Offset(318f, 394f),
            outerRadius = 80f,
            stickValue = state.leftStick,
            ringColor = GamepadPalette.Ps4Blue,
            ringInnerHighlight = Color(0xFF8CC4FF),
            clicked = GamepadButton.LS in state.heldButtons,
        )
    }
    drawEditableControl(GamepadControlId.RIGHT_STICK, geometries, layout) {
        drawAnalogStick(
            center = Offset(682f, 394f),
            outerRadius = 80f,
            stickValue = state.rightStick,
            ringColor = GamepadPalette.Ps4Cyan,
            ringInnerHighlight = Color(0xFF9DF0FF),
            clicked = GamepadButton.RS in state.heldButtons,
        )
    }

    // 10. Center PS Logo button + flanking mic & dot buttons
    val ps4MicPressed = GamepadButton.MUTE in state.heldButtons
    drawSmallRoundConsoleButton(
        center = Offset(430f, 402f),
        radius = 18f,
        pressed = ps4MicPressed || state.micActive,
        accent = if (state.micActive) GamepadPalette.StatusConnected else GamepadPalette.Ps4Cyan,
    ) { c ->
        drawMicIcon(
            c,
            15f,
            when {
                state.micActive -> GamepadPalette.StatusConnected
                ps4MicPressed -> Color.White
                else -> GamepadPalette.TextSecondary
            },
            muted = !state.micActive,
        )
    }

    drawPlayStationGuideButton(
        center = Offset(500f, 398f),
        radius = 30f,
        ringColor = GamepadPalette.Ps4Blue,
        pressed = GamepadButton.GUIDE in state.heldButtons,
    )
    drawGameAudioToggleButton(
        center = Offset(500f, 340f),
        radius = 18f,
        active = state.gameAudioActive,
        accent = GamepadPalette.Ps4Cyan,
    )

    drawSmallRoundConsoleButton(
        center = Offset(570f, 402f),
        radius = 18f,
        pressed = GamepadButton.TOUCHPAD in state.heldButtons,
        accent = GamepadPalette.Ps4Cyan,
    ) { c ->
        drawCircle(
            color = if (GamepadButton.TOUCHPAD in state.heldButtons) GamepadPalette.Ps4Cyan else Color(0xFF909CAE),
            radius = 4.8f,
            center = c,
        )
    }

    // Dedicated L3 / R3 analog click buttons
    drawEditableControl(GamepadControlId.L3, geometries, layout) {
        drawStickClickPill(
            rect = Rect(160f - lw - 34f, 436f, 160f - lw + 34f, 468f),
            label = "L3",
            accent = GamepadPalette.Ps4Blue,
            pressed = GamepadButton.LS in state.heldButtons,
            textMeasurer = textMeasurer,
            density = density,
        )
    }
    drawEditableControl(GamepadControlId.R3, geometries, layout) {
        drawStickClickPill(
            rect = Rect(840f + rw - 34f, 436f, 840f + rw + 34f, 468f),
            label = "R3",
            accent = GamepadPalette.Ps4Cyan,
            pressed = GamepadButton.RS in state.heldButtons,
            textMeasurer = textMeasurer,
            density = density,
        )
    }

    // 11. Bottom telemetry dock bar
    drawPlayStationBottomDock(viewport, state, isPs5 = false, textMeasurer, density)
}

// ─────────────────────────────────────────────────────────────────────────────
// PS5 — DualSense Renderer
// ─────────────────────────────────────────────────────────────────────────────

fun DrawScope.drawPs5Gamepad(
    viewport: GamepadViewport,
    state: GamepadVisualState,
    mode: Mode,
    textMeasurer: TextMeasurer,
    density: Density,
    layout: GamepadLayoutConfig = GamepadLayoutConfig.EMPTY,
    geometries: Map<GamepadControlId, GamepadControlGeometry> = emptyMap(),
) {
    val lw = viewport.wingSpread
    val rw = viewport.wingSpread

    // 1. Dark sculpted DualSense slate background with subtle metallic contour ridges
    drawRect(
        brush = Brush.verticalGradient(
            colors = listOf(Color(0xFF151A24), Color(0xFF10141C), Color(0xFF0A0D12)),
            startY = viewport.designMinY,
            endY = viewport.designMaxY,
        ),
        topLeft = Offset(viewport.designMinX, viewport.designMinY),
        size = Size(viewport.designMaxX - viewport.designMinX, viewport.designMaxY - viewport.designMinY),
    )

    // Subtle sweeping DualSense upper contour ridges catching faint blue-silver light
    val ridgeLeft = Path().apply {
        moveTo(viewport.designMinX, 148f)
        lineTo(310f, 148f)
        cubicTo(324f, 148f, 336f, 156f, 342f, 174f)
    }
    val ridgeRight = Path().apply {
        moveTo(viewport.designMaxX, 148f)
        lineTo(690f, 148f)
        cubicTo(676f, 148f, 664f, 156f, 658f, 174f)
    }
    val ridgeLowerLeft = Path().apply {
        moveTo(100f - lw, 412f)
        cubicTo(170f - lw, 376f, 224f, 340f, 290f, 318f)
    }
    val ridgeLowerRight = Path().apply {
        moveTo(900f + rw, 412f)
        cubicTo(830f + rw, 376f, 776f, 340f, 710f, 318f)
    }
    val subtleRidge = Color(0xFF5D708B).copy(alpha = 0.24f)
    listOf(ridgeLeft, ridgeRight, ridgeLowerLeft, ridgeLowerRight).forEach {
        drawPath(it, subtleRidge, style = Stroke(1.8f))
    }

    // 2. Subtle dark blue glow cast behind DualSense touchpad sides
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(GamepadPalette.Ps5Blue.copy(alpha = 0.20f), Color.Transparent),
            center = Offset(346f, 228f),
            radius = 96f,
        ),
        radius = 96f,
        center = Offset(346f, 228f),
    )
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(GamepadPalette.Ps5Blue.copy(alpha = 0.20f), Color.Transparent),
            center = Offset(654f, 228f),
            radius = 96f,
        ),
        radius = 96f,
        center = Offset(654f, 228f),
    )

    // 3. Top status pill with outlined PS5 badge
    drawPs5TopStatusPill(state, mode, textMeasurer, density)

    // 4. DualSense luminous shoulder triggers — symmetrically mirrored: L2/L1 ↔ R1/R2
    drawEditableControl(GamepadControlId.L2, geometries, layout) {
        drawShoulderButton(
            path = ps5OuterTriggerLeft(lw),
            bounds = Rect(46f - lw, 44f, 158f - lw, 140f),
            label = "L2",
            textMeasurer = textMeasurer,
            density = density,
            glowColor = Color(0xFF7FAEF8),
            rimHighlight = GamepadPalette.Ps5Ice,
            labelColor = Color(0xFFEAF2FC),
            pressAmount = state.leftTrigger,
            labelOffset = Offset(0f, -8f),
        )
    }
    drawEditableControl(GamepadControlId.L1, geometries, layout) {
        drawShoulderButton(
            path = ps5InnerTriggerLeft(lw),
            bounds = Rect(168f - lw, 44f, 286f - lw, 116f),
            label = "L1",
            textMeasurer = textMeasurer,
            density = density,
            glowColor = Color(0xFF7FAEF8),
            rimHighlight = GamepadPalette.Ps5Ice,
            labelColor = Color(0xFFEAF2FC),
            pressAmount = if (GamepadButton.LB in state.heldButtons) 1f else 0f,
            labelOffset = Offset(0f, -2f),
        )
    }
    drawEditableControl(GamepadControlId.R1, geometries, layout) {
        drawShoulderButton(
            path = ps5InnerTriggerRight(rw),
            bounds = Rect(714f + rw, 44f, 832f + rw, 116f),
            label = "R1",
            textMeasurer = textMeasurer,
            density = density,
            glowColor = Color(0xFF7FAEF8),
            rimHighlight = GamepadPalette.Ps5Ice,
            labelColor = Color(0xFFEAF2FC),
            pressAmount = if (GamepadButton.RB in state.heldButtons) 1f else 0f,
            labelOffset = Offset(0f, -2f),
        )
    }
    drawEditableControl(GamepadControlId.R2, geometries, layout) {
        drawShoulderButton(
            path = ps5OuterTriggerRight(rw),
            bounds = Rect(842f + rw, 44f, 954f + rw, 140f),
            label = "R2",
            textMeasurer = textMeasurer,
            density = density,
            glowColor = Color(0xFF7FAEF8),
            rimHighlight = GamepadPalette.Ps5Ice,
            labelColor = Color(0xFFEAF2FC),
            pressAmount = state.rightTrigger,
            labelOffset = Offset(0f, -8f),
        )
    }

    // 5. Tilted DualSense CREATE & OPTIONS pill buttons
    drawConsolePillButton(
        center = Offset(302f, 206f),
        width = 18f,
        height = 42f,
        rotationDeg = -13f,
        pressed = GamepadButton.BACK in state.heldButtons,
        accent = GamepadPalette.Ps5Blue,
        label = "CREATE",
        labelY = 248f,
        textMeasurer = textMeasurer,
        density = density,
    )
    drawConsolePillButton(
        center = Offset(698f, 206f),
        width = 18f,
        height = 42f,
        rotationDeg = 13f,
        pressed = GamepadButton.START in state.heldButtons,
        accent = GamepadPalette.Ps5Blue,
        label = "OPTIONS",
        labelY = 248f,
        textMeasurer = textMeasurer,
        density = density,
    )

    // 6. Signature trapezoidal DualSense Touchpad with glowing slanted side lightbars
    drawPs5Touchpad(pressed = GamepadButton.TOUCHPAD in state.heldButtons)

    // 7. Speaker grill dot array under touchpad center
    val speakerYTop = 326f
    val speakerYBot = 340f
    for (i in -2..2) {
        drawCircle(Color(0xFF070A0E), 3.4f, Offset(500f + i * 16f, speakerYTop))
        drawCircle(Color.White.copy(alpha = 0.08f), 3.4f, Offset(500f + i * 16f, speakerYTop), style = Stroke(0.9f))
    }
    for (i in -2..2) {
        drawCircle(Color(0xFF070A0E), 3.4f, Offset(500f + i * 16f, speakerYBot))
        drawCircle(Color.White.copy(alpha = 0.08f), 3.4f, Offset(500f + i * 16f, speakerYBot), style = Stroke(0.9f))
    }

    // 8. Left circular D-Pad (sleek dark matte saucer with crisp outlined white triangles)
    drawEditableControl(GamepadControlId.DPAD, geometries, layout) {
        drawPlayStationDpad(
            center = Offset(166f - lw, 280f),
            outerRadius = 96f,
            held = state.heldButtons,
            isPs5 = true,
        )
    }

    // 9. Right neon PlayStation action buttons (△ ○ ✕ □) — grands boutons style Arcade (r=48 visuel / 50 tactile, orbite 82)
    drawEditableControl(GamepadControlId.FACE_CLUSTER, geometries, layout) {
        drawPlayStationFaceCluster(
            center = Offset(846f + rw, 286f),
            orbitRadius = 82f,
            buttonRadius = 48f,
            held = state.heldButtons,
        )
    }

    // 10. Symmetrical DualSense analog sticks (ice-white/blue glow ring, outer ticks, cyan center dot!) — base 116 dp
    drawEditableControl(GamepadControlId.LEFT_STICK, geometries, layout) {
        drawAnalogStick(
            center = Offset(326f, 392f),
            outerRadius = 80f,
            stickValue = state.leftStick,
            ringColor = Color(0xFFA8CCFF),
            ringInnerHighlight = Color.White,
            centerDotColor = GamepadPalette.Ps5CyanDot,
            clicked = GamepadButton.LS in state.heldButtons,
            tickOutside = true,
        )
    }
    drawEditableControl(GamepadControlId.RIGHT_STICK, geometries, layout) {
        drawAnalogStick(
            center = Offset(674f, 392f),
            outerRadius = 80f,
            stickValue = state.rightStick,
            ringColor = Color(0xFFA8CCFF),
            ringInnerHighlight = Color.White,
            centerDotColor = GamepadPalette.Ps5CyanDot,
            clicked = GamepadButton.RS in state.heldButtons,
            tickOutside = true,
        )
    }

    // 11. Horizontal mic pill button centered between left stick and PS button
    drawPs5HorizontalPill(
        center = Offset(439f, 390f),
        pressed = GamepadButton.MUTE in state.heldButtons,
        mutedIcon = !state.micActive,
        activeMic = state.micActive,
    )
    drawPlayStationGuideButton(
        center = Offset(500f, 392f),
        radius = 28f,
        ringColor = Color(0xFF9AC2FF),
        pressed = GamepadButton.GUIDE in state.heldButtons,
    )
    drawGameAudioToggleButton(
        center = Offset(500f, 340f),
        radius = 18f,
        active = state.gameAudioActive,
        accent = GamepadPalette.Ps5Blue,
    )

    // Dedicated L3 / R3 analog click buttons
    drawEditableControl(GamepadControlId.L3, geometries, layout) {
        drawStickClickPill(
            rect = Rect(166f - lw - 34f, 436f, 166f - lw + 34f, 468f),
            label = "L3",
            accent = GamepadPalette.Ps5Blue,
            pressed = GamepadButton.LS in state.heldButtons,
            textMeasurer = textMeasurer,
            density = density,
        )
    }
    drawEditableControl(GamepadControlId.R3, geometries, layout) {
        drawStickClickPill(
            rect = Rect(834f + rw - 34f, 436f, 834f + rw + 34f, 468f),
            label = "R3",
            accent = GamepadPalette.Ps5CyanDot,
            pressed = GamepadButton.RS in state.heldButtons,
            textMeasurer = textMeasurer,
            density = density,
        )
    }

    // 12. Bottom telemetry dock bar
    drawPlayStationBottomDock(viewport, state, isPs5 = true, textMeasurer, density)
}

// ─────────────────────────────────────────────────────────────────────────────
// Shared PlayStation Sub-Components
// ─────────────────────────────────────────────────────────────────────────────

private fun DrawScope.drawPs4TopStatusPill(
    state: GamepadVisualState,
    mode: Mode,
    textMeasurer: TextMeasurer,
    density: Density,
) {
    val rect = Rect(300f, 24f, 700f, 102f)
    // Ambient drop shadow
    drawRoundRect(
        color = Color.Black.copy(alpha = 0.55f),
        topLeft = Offset(rect.left, rect.top + 6f),
        size = rect.size,
        cornerRadius = CornerRadius(39f),
    )
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFF1D232E), Color(0xFF12161E))),
        topLeft = rect.topLeft,
        size = rect.size,
        cornerRadius = CornerRadius(39f),
    )
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.22f), Color(0xFF283244))),
        topLeft = rect.topLeft,
        size = rect.size,
        cornerRadius = CornerRadius(39f),
        style = Stroke(1.4f),
    )

    // Target PC name + live green CONNECTED dot
    drawDesignText(
        textMeasurer, density,
        text = state.targetName.take(14),
        center = Offset(334f, 50f),
        sizeUnits = 18.0f,
        color = GamepadPalette.TextPrimary,
        weight = FontWeight.Bold,
        anchorStart = true,
    )
    val statusColor = when {
        state.isDemoMode -> GamepadPalette.StatusConnecting
        state.txPulse -> Color.White
        state.connected -> GamepadPalette.StatusConnected
        else -> GamepadPalette.StatusConnecting
    }
    val statusText = when {
        state.isDemoMode -> "APERÇU · DÉMO"
        state.reconnecting -> "Reconnexion…"
        state.connected -> "CONNECTED"
        else -> "CONNECTING"
    }
    drawCircle(statusColor.copy(alpha = if (state.txPulse) 0.55f else 0.35f), if (state.txPulse) 10f else 8f, Offset(340f, 76f))
    drawCircle(statusColor, 4.3f, Offset(340f, 76f))
    drawDesignText(
        textMeasurer, density,
        text = statusText,
        center = Offset(352f, 76f),
        sizeUnits = 11.0f,
        color = if (state.isDemoMode || state.reconnecting) GamepadPalette.StatusConnecting else GamepadPalette.StatusConnected,
        weight = FontWeight.SemiBold,
        letterSpacingUnits = 0.4f,
        anchorStart = true,
    )

    // Vertical divider
    drawLine(Color(0xFF2D3748), Offset(470f, 42f), Offset(470f, 84f), 1.4f)

    // Mode + dynamically positioned icon + link telemetry
    val modeSize = 16.0f
    val modeStartX = 486f
    drawDesignText(
        textMeasurer, density,
        text = state.modeLabel,
        center = Offset(modeStartX, 50f),
        sizeUnits = modeSize,
        color = GamepadPalette.TextPrimary,
        weight = FontWeight.Medium,
        anchorStart = true,
    )
    val modeW = measureDesignTextWidth(textMeasurer, density, state.modeLabel, modeSize, FontWeight.Medium)
    val iconCenter = Offset((modeStartX + modeW + 14f).coerceAtMost(588f), 50f)
    if (iconCenter.x < 590f) {
        when (mode) {
            Mode.WIFI -> drawWifiIcon(iconCenter, 15f, Color(0xFFD5E1F0))
            Mode.BLUETOOTH -> drawBluetoothIcon(iconCenter, 15f, Color(0xFFD5E1F0))
            Mode.USB -> drawUsbIcon(iconCenter, 15f, Color(0xFFD5E1F0))
        }
    }
    drawDesignText(
        textMeasurer, density,
        text = "${state.linkLabel} · ${state.latencyText}",
        center = Offset(modeStartX, 76f),
        sizeUnits = 12.6f,
        color = GamepadPalette.TextSecondary,
        weight = FontWeight.Normal,
        anchorStart = true,
    )

    // Solid glowing blue PS4 badge
    val badge = Rect(606f, 46f, 672f, 80f)
    drawGlowRoundRect(badge.topLeft, badge.size, 8f, GamepadPalette.Ps4Blue, coreWidth = 1.2f, intensity = 0.8f)
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(GamepadPalette.Ps4BadgeTop, GamepadPalette.Ps4BadgeBottom)),
        topLeft = badge.topLeft,
        size = badge.size,
        cornerRadius = CornerRadius(8f),
    )
    drawRoundRect(
        color = Color(0xFF7CB7FF).copy(alpha = 0.5f),
        topLeft = badge.topLeft,
        size = badge.size,
        cornerRadius = CornerRadius(8f),
        style = Stroke(1.0f),
    )
    drawDesignText(
        textMeasurer, density,
        text = "PS4",
        center = badge.center,
        sizeUnits = 16.5f,
        color = Color.White,
        weight = FontWeight.ExtraBold,
        letterSpacingUnits = 0.8f,
    )
}

private fun DrawScope.drawPs5TopStatusPill(
    state: GamepadVisualState,
    mode: Mode,
    textMeasurer: TextMeasurer,
    density: Density,
) {
    val rect = Rect(318f, 28f, 682f, 100f)
    drawRoundRect(
        color = Color.Black.copy(alpha = 0.5f),
        topLeft = Offset(rect.left, rect.top + 5f),
        size = rect.size,
        cornerRadius = CornerRadius(18f),
    )
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFF1A202B), Color(0xFF11161E))),
        topLeft = rect.topLeft,
        size = rect.size,
        cornerRadius = CornerRadius(18f),
    )
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFF4F5E75), Color(0xFF283242))),
        topLeft = rect.topLeft,
        size = rect.size,
        cornerRadius = CornerRadius(18f),
        style = Stroke(1.4f),
    )

    drawDesignText(
        textMeasurer, density,
        text = state.targetName.take(14),
        center = Offset(342f, 52f),
        sizeUnits = 16.5f,
        color = GamepadPalette.TextPrimary,
        weight = FontWeight.Bold,
        anchorStart = true,
    )
    val statusColor = when {
        state.isDemoMode -> GamepadPalette.StatusConnecting
        state.txPulse -> Color.White
        state.connected -> GamepadPalette.StatusConnected
        else -> GamepadPalette.StatusConnecting
    }
    val statusText = when {
        state.isDemoMode -> "APERÇU · DÉMO"
        state.reconnecting -> "Reconnexion…"
        state.connected -> "CONNECTED"
        else -> "CONNECTING"
    }
    drawCircle(statusColor.copy(alpha = if (state.txPulse) 0.55f else 0.3f), if (state.txPulse) 9f else 7f, Offset(348f, 76f))
    drawCircle(statusColor, 4.0f, Offset(348f, 76f))
    drawDesignText(
        textMeasurer, density,
        text = statusText,
        center = Offset(359f, 76f),
        sizeUnits = 10.6f,
        color = if (state.isDemoMode || state.reconnecting) GamepadPalette.StatusConnecting else GamepadPalette.StatusConnected,
        weight = FontWeight.SemiBold,
        anchorStart = true,
    )

    drawLine(Color(0xFF2D3748), Offset(466f, 44f), Offset(466f, 84f), 1.2f)

    val modeStartX = 480f
    val modeSize = 15.2f
    drawDesignText(
        textMeasurer, density,
        text = state.modeLabel,
        center = Offset(modeStartX, 52f),
        sizeUnits = modeSize,
        color = GamepadPalette.TextPrimary,
        weight = FontWeight.Medium,
        anchorStart = true,
    )
    val modeW = measureDesignTextWidth(textMeasurer, density, state.modeLabel, modeSize, FontWeight.Medium)
    val iconCenter = Offset((modeStartX + modeW + 13f).coerceAtMost(572f), 52f)
    if (iconCenter.x < 574f) {
        when (mode) {
            Mode.WIFI -> drawWifiIcon(iconCenter, 15f, GamepadPalette.TextSecondary)
            Mode.BLUETOOTH -> drawBluetoothIcon(iconCenter, 15f, GamepadPalette.TextSecondary)
            Mode.USB -> drawUsbIcon(iconCenter, 15f, GamepadPalette.TextSecondary)
        }
    }
    drawDesignText(
        textMeasurer, density,
        text = "${state.linkLabel} · ${state.latencyText}",
        center = Offset(modeStartX, 76f),
        sizeUnits = 11.6f,
        color = GamepadPalette.TextSecondary,
        weight = FontWeight.Normal,
        anchorStart = true,
    )

    // Framed PS5 badge
    val badge = Rect(586f, 47f, 662f, 81f)
    drawRoundRect(
        color = Color(0xFF1A2536),
        topLeft = badge.topLeft,
        size = badge.size,
        cornerRadius = CornerRadius(7f),
    )
    drawRoundRect(
        color = Color(0xFF6B8FB8),
        topLeft = badge.topLeft,
        size = badge.size,
        cornerRadius = CornerRadius(7f),
        style = Stroke(1.3f),
    )
    drawDesignText(
        textMeasurer, density,
        text = "PS5",
        center = badge.center,
        sizeUnits = 19.5f,
        color = Color(0xFFE6F0FC),
        weight = FontWeight.Bold,
        letterSpacingUnits = 1.2f,
    )
}

private fun DrawScope.drawPs4Touchpad(rect: Rect, pressed: Boolean) {
    val cr = CornerRadius(18f, 18f)
    val padPath = Path().apply { addRoundRect(RoundRect(rect, cr)) }

    // Recessed frame
    drawRoundRect(
        color = Color(0xFF06080B),
        topLeft = Offset(rect.left - 4f, rect.top - 4f),
        size = Size(rect.width + 8f, rect.height + 8f),
        cornerRadius = CornerRadius(22f),
    )
    drawPath(
        path = padPath,
        brush = Brush.verticalGradient(
            colors = listOf(Color(0xFF1C2330), Color(0xFF131822), Color(0xFF0F131A)),
            startY = rect.top,
            endY = rect.bottom,
        ),
    )

    // Micro-dot pattern
    drawMicroDotGrid(rect, padPath, spacing = 9.0f, dotRadius = 1.15f, dotColor = Color(0xFF4B586F))

    // Signature glowing cyan top lightbar spilling gently onto the dotted surface
    clipPath(padPath) {
        val spillBoost = if (pressed) 1.45f else 1.0f
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(
                    Color(0xFF8BEFFF).copy(alpha = (0.48f * spillBoost).coerceAtMost(0.85f)),
                    GamepadPalette.Ps4Cyan.copy(alpha = (0.20f * spillBoost).coerceAtMost(0.55f)),
                    Color.Transparent,
                ),
                startY = rect.top,
                endY = rect.top + 68f,
            ),
            topLeft = rect.topLeft,
            size = Size(rect.width, 72f),
        )
        // Bright lightbar core across the top center edge
        drawLine(
            brush = Brush.horizontalGradient(
                colors = listOf(Color.Transparent, Color(0xFF4FD8FF), Color(0xFFD0F9FF), Color(0xFF4FD8FF), Color.Transparent),
                startX = rect.left + 14f,
                endX = rect.right - 14f,
            ),
            start = Offset(rect.left + 14f, rect.top + 3.2f),
            end = Offset(rect.right - 14f, rect.top + 3.2f),
            strokeWidth = 6.4f,
            cap = StrokeCap.Round,
        )
        drawLine(
            brush = Brush.horizontalGradient(
                colors = listOf(Color.Transparent, Color.White, Color.Transparent),
                startX = rect.left + 68f,
                endX = rect.right - 68f,
            ),
            start = Offset(rect.left + 68f, rect.top + 2.5f),
            end = Offset(rect.right - 68f, rect.top + 2.5f),
            strokeWidth = 2.6f,
            cap = StrokeCap.Round,
        )
    }

    // Bevel border
    drawPath(
        path = padPath,
        color = if (pressed) GamepadPalette.Ps4Cyan.copy(alpha = 0.85f) else Color(0xFF323C4D),
        style = Stroke(if (pressed) 2.4f else 1.5f),
    )
}

private fun DrawScope.drawPs5Touchpad(pressed: Boolean) {
    // Sleek DualSense trapezoid (wider top, gently narrower bottom)
    val topL = 338f
    val topR = 662f
    val botL = 368f
    val botR = 632f
    val topY = 148f
    val botY = 304f

    val padPath = Path().apply {
        moveTo(topL + 18f, topY)
        lineTo(topR - 18f, topY)
        quadraticTo(topR, topY, topR - 3f, topY + 20f)
        lineTo(botR + 4f, botY - 20f)
        quadraticTo(botR, botY, botR - 20f, botY)
        lineTo(botL + 20f, botY)
        quadraticTo(botL, botY, botL - 4f, botY - 20f)
        lineTo(topL + 3f, topY + 20f)
        quadraticTo(topL, topY, topL + 18f, topY)
        close()
    }

    // Deep recessed outer frame
    drawPath(padPath, Color(0xFF06080C), style = Stroke(10f, join = StrokeJoin.Round))
    drawPath(
        path = padPath,
        brush = Brush.verticalGradient(
            colors = listOf(Color(0xFF212936), Color(0xFF151B25), Color(0xFF10151D)),
            startY = topY,
            endY = botY,
        ),
    )

    // Dotted surface
    drawMicroDotGrid(Rect(topL, topY, topR, botY), padPath, spacing = 9.0f, dotRadius = 1.1f, dotColor = Color(0xFF53637C))

    // Signature inner L-shaped corner brackets inside touchpad
    val bColor = Color(0xFF6B7F99).copy(alpha = 0.65f)
    val bStroke = 1.4f
    listOf(
        // Top-left
        listOf(Offset(topL + 22f, topY + 34f), Offset(topL + 22f, topY + 18f), Offset(topL + 40f, topY + 18f)),
        // Top-right
        listOf(Offset(topR - 40f, topY + 18f), Offset(topR - 22f, topY + 18f), Offset(topR - 22f, topY + 34f)),
        // Bottom-left
        listOf(Offset(botL + 16f, botY - 34f), Offset(botL + 18f, botY - 18f), Offset(botL + 36f, botY - 18f)),
        // Bottom-right
        listOf(Offset(botR - 36f, botY - 18f), Offset(botR - 18f, botY - 18f), Offset(botR - 16f, botY - 34f)),
    ).forEach { pts ->
        val bp = Path().apply {
            moveTo(pts[0].x, pts[0].y)
            lineTo(pts[1].x, pts[1].y)
            lineTo(pts[2].x, pts[2].y)
        }
        drawPath(bp, bColor, style = Stroke(bStroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }

    // Crisp rim outline
    drawPath(
        path = padPath,
        brush = Brush.verticalGradient(
            colors = listOf(Color(0xFF5C6E8A), Color(0xFF2B3647)),
            startY = topY,
            endY = botY,
        ),
        style = Stroke(if (pressed) 2.5f else 1.7f),
    )

    // Signature DualSense glowing blue slanted side lightbars
    val glowMult = if (pressed) 1.45f else 1.0f
    drawGlowLine(Offset(topL - 3f, topY + 24f), Offset(botL - 7f, botY - 22f), GamepadPalette.Ps5Blue, coreWidth = 3.8f, intensity = 1.05f * glowMult)
    drawGlowLine(Offset(topR + 3f, topY + 24f), Offset(botR + 7f, botY - 22f), GamepadPalette.Ps5Blue, coreWidth = 3.8f, intensity = 1.05f * glowMult)
}

private fun DrawScope.drawPlayStationDpad(
    center: Offset,
    outerRadius: Float,
    held: Set<GamepadButton>,
    isPs5: Boolean,
) {
    // Saucer base
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(Color(0xFF1E2430), Color(0xFF131820), Color(0xFF0C1016)),
            center = Offset(center.x - 16f, center.y - 20f),
            radius = outerRadius * 1.2f,
        ),
        radius = outerRadius,
        center = center,
    )

    if (isPs5) {
        drawCircle(
            brush = Brush.linearGradient(
                colors = listOf(Color(0xFF566378), Color(0xFF252D3A), Color(0xFF10151D)),
                start = Offset(center.x - outerRadius, center.y - outerRadius),
                end = Offset(center.x + outerRadius, center.y + outerRadius),
            ),
            radius = outerRadius,
            center = center,
            style = Stroke(2.2f),
        )
    } else {
        drawGlowCircle(
            center = center,
            radius = outerRadius,
            color = GamepadPalette.Ps4Cyan,
            coreWidth = 2.6f,
            intensity = 1.05f,
            brightCore = true,
        )
    }

    // 4 sculpted PlayStation directional keys pointing inward
    val dirs = listOf(
        Triple(GamepadButton.DPAD_UP, -90f, Offset(center.x, center.y - outerRadius * 0.49f)),
        Triple(GamepadButton.DPAD_DOWN, 90f, Offset(center.x, center.y + outerRadius * 0.49f)),
        Triple(GamepadButton.DPAD_LEFT, 180f, Offset(center.x - outerRadius * 0.49f, center.y)),
        Triple(GamepadButton.DPAD_RIGHT, 0f, Offset(center.x + outerRadius * 0.49f, center.y)),
    )

    dirs.forEach { (btn, angleDeg, keyCenter) ->
        val pressed = btn in held
        val accent = if (isPs5) GamepadPalette.Ps5Blue else GamepadPalette.Ps4Cyan
        val kp = psDpadKeyPath(center, outerRadius, angleDeg)

        // Anchored dark socket cavity behind each D-pad cap so sinking reads clearly
        drawPath(kp, Color.Black.copy(alpha = if (pressed) 0.88f else 0.65f), style = Stroke(if (pressed) 7f else 5.5f, join = StrokeJoin.Round))
        if (pressed) drawPath(kp, Color(0xFF040609))

        withTransform({
            if (pressed) {
                translate(left = 0f, top = 2.0f)
                scale(scaleX = 0.88f, scaleY = 0.88f, pivot = keyCenter)
            }
        }) {
            if (pressed) {
                drawGlowPath(kp, accent, coreWidth = 2.2f, intensity = 1.1f)
            }
            drawPath(
                path = kp,
                brush = Brush.verticalGradient(
                    colors = if (pressed) listOf(Color(0xFF0D121B), lerpColor(Color(0xFF1A2535), accent, 0.30f))
                    else listOf(Color(0xFF343D4C), Color(0xFF1D232E), Color(0xFF141820)),
                    startY = keyCenter.y - 24f,
                    endY = keyCenter.y + 24f,
                ),
            )
            drawPath(
                path = kp,
                color = if (pressed) Color.White.copy(alpha = 0.88f) else Color.White.copy(alpha = if (isPs5) 0.28f else 0.16f),
                style = Stroke(1.4f, join = StrokeJoin.Round),
            )

            // Arrow triangle inside each key sinks with the cap
            val triCenter = when (btn) {
                GamepadButton.DPAD_UP -> Offset(center.x, center.y - outerRadius * 0.56f)
                GamepadButton.DPAD_DOWN -> Offset(center.x, center.y + outerRadius * 0.56f)
                GamepadButton.DPAD_LEFT -> Offset(center.x - outerRadius * 0.56f, center.y)
                GamepadButton.DPAD_RIGHT -> Offset(center.x + outerRadius * 0.56f, center.y)
                else -> keyCenter
            }
            val tri = trianglePath(triCenter, 10.5f, angleDeg)
            if (isPs5) {
                if (pressed) drawGlowPath(tri, GamepadPalette.Ps5Blue, coreWidth = 2.0f, intensity = 1.2f)
                drawPath(tri, if (pressed) Color.White else GamepadPalette.Ps5Ice, style = Stroke(2.0f, join = StrokeJoin.Round))
            } else {
                drawPath(tri, GamepadPalette.Ps4Cyan.copy(alpha = if (pressed) 0.55f else 0.28f), style = Stroke(4.5f, join = StrokeJoin.Round))
                drawPath(tri, if (pressed) Color.White else Color(0xFF5FE4FF))
            }
        }
    }
}

private fun psDpadKeyPath(center: Offset, outerR: Float, angleDeg: Float): Path {
    // Build pointing along +X (right) then rotate to angleDeg.
    val rad = Math.toRadians(angleDeg.toDouble())
    val c = kotlin.math.cos(rad).toFloat()
    val s = kotlin.math.sin(rad).toFloat()
    fun pt(lx: Float, ly: Float) = Offset(center.x + lx * c - ly * s, center.y + lx * s + ly * c)

    val tipX = outerR * 0.14f
    val shoulderX = outerR * 0.36f
    val backX = outerR * 0.80f
    val halfW = outerR * 0.255f
    val cr = 6f

    return Path().apply {
        val pTip = pt(tipX, 0f)
        val pTopShoulder = pt(shoulderX, -halfW)
        val pTopBack = pt(backX - cr, -halfW)
        val pTopBackCorner = pt(backX, -halfW + cr)
        val pBotBackCorner = pt(backX, halfW - cr)
        val pBotBack = pt(backX - cr, halfW)
        val pBotShoulder = pt(shoulderX, halfW)

        moveTo(pTip.x, pTip.y)
        lineTo(pTopShoulder.x, pTopShoulder.y)
        lineTo(pTopBack.x, pTopBack.y)
        quadraticTo(pt(backX, -halfW).x, pt(backX, -halfW).y, pTopBackCorner.x, pTopBackCorner.y)
        lineTo(pBotBackCorner.x, pBotBackCorner.y)
        quadraticTo(pt(backX, halfW).x, pt(backX, halfW).y, pBotBack.x, pBotBack.y)
        lineTo(pBotShoulder.x, pBotShoulder.y)
        close()
    }
}

private fun DrawScope.drawPlayStationFaceCluster(
    center: Offset,
    orbitRadius: Float,
    buttonRadius: Float,
    held: Set<GamepadButton>,
) {
    val buttons = listOf(
        Triple(GamepadButton.Y, Offset(center.x, center.y - orbitRadius), GamepadPalette.PsTriangle to 0),
        Triple(GamepadButton.X, Offset(center.x - orbitRadius, center.y), GamepadPalette.PsSquare to 1),
        Triple(GamepadButton.B, Offset(center.x + orbitRadius, center.y), GamepadPalette.PsCircle to 2),
        Triple(GamepadButton.A, Offset(center.x, center.y + orbitRadius), GamepadPalette.PsCross to 3),
    )
    buttons.forEach { (btn, pos, meta) ->
        val (color, symIndex) = meta
        drawNeonFaceButton(
            pos, buttonRadius, color,
            pressed = btn in held,
        ) { c, half, symColor ->
            drawPsFaceSymbol(symIndex, c, half, symColor, color)
        }
    }
}

private fun DrawScope.drawPlayStationGuideButton(
    center: Offset,
    radius: Float,
    ringColor: Color,
    pressed: Boolean,
) {
    val boost = if (pressed) 1.5f else 1.0f
    drawGlowCircle(center, radius, ringColor, coreWidth = 2.4f, intensity = 0.95f * boost, brightCore = true)
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(Color(0xFF2B3546), Color(0xFF131822), Color(0xFF0A0D12)),
            center = Offset(center.x - 6f, center.y - 8f),
            radius = radius * 1.2f,
        ),
        radius = radius - 2f,
        center = center,
    )
    drawPlayStationLogo(center, radius * 1.15f, if (pressed) Color.White else Color(0xFFD8E4F2))
}

private fun DrawScope.drawSmallRoundConsoleButton(
    center: Offset,
    radius: Float,
    pressed: Boolean,
    accent: Color,
    drawContent: DrawScope.(Offset) -> Unit,
) {
    if (pressed) {
        drawGlowCircle(center, radius, accent, coreWidth = 1.6f, intensity = 1.1f)
    }
    drawCircle(
        brush = Brush.verticalGradient(listOf(Color(0xFF272E3B), Color(0xFF13171F))),
        radius = radius,
        center = center,
    )
    drawCircle(
        color = if (pressed) accent else Color(0xFF3E485B),
        radius = radius,
        center = center,
        style = Stroke(1.3f),
    )
    drawContent(center)
}

private fun DrawScope.drawPs5HorizontalPill(
    center: Offset,
    pressed: Boolean,
    mutedIcon: Boolean,
    activeMic: Boolean = false,
) {
    val w = 36f
    val h = 14f
    val topLeft = Offset(center.x - w * 0.5f, center.y - h * 0.5f)
    val glowAccent = if (activeMic) GamepadPalette.StatusConnected else GamepadPalette.Ps5Blue
    if (pressed || activeMic) {
        drawGlowRoundRect(topLeft, Size(w, h), h * 0.5f, glowAccent, coreWidth = 1.4f, intensity = if (activeMic) 1.25f else 1.1f)
    }
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFF3A4454), Color(0xFF1A202B))),
        topLeft = topLeft,
        size = Size(w, h),
        cornerRadius = CornerRadius(h * 0.5f),
    )
    drawRoundRect(
        color = if (activeMic) GamepadPalette.StatusConnected.copy(alpha = 0.9f) else Color.White.copy(alpha = if (pressed) 0.7f else 0.25f),
        topLeft = topLeft,
        size = Size(w, h),
        cornerRadius = CornerRadius(h * 0.5f),
        style = Stroke(1.1f),
    )
    val iconColor = when {
        activeMic -> GamepadPalette.StatusConnected
        pressed -> Color.White
        else -> GamepadPalette.TextSecondary
    }
    drawMicIcon(Offset(center.x, center.y + 24f), 14f, iconColor, muted = mutedIcon)
}

private fun DrawScope.drawPlayStationBottomDock(
    viewport: GamepadViewport,
    state: GamepadVisualState,
    isPs5: Boolean,
    textMeasurer: TextMeasurer,
    density: Density,
) {
    val dockLeft = 88f
    val dockRight = 912f
    val dockTop = 490f
    val dockBottom = viewport.designMaxY + 4f

    val dockPath = if (isPs5) {
        Path().apply {
            moveTo(dockLeft, dockBottom)
            lineTo(dockLeft + 18f, dockTop)
            lineTo(dockRight - 18f, dockTop)
            lineTo(dockRight, dockBottom)
            close()
        }
    } else {
        Path().apply {
            addRoundRect(RoundRect(Rect(dockLeft, dockTop, dockRight, dockBottom + 16f), CornerRadius(14f)))
        }
    }

    drawPath(
        path = dockPath,
        brush = Brush.verticalGradient(listOf(Color(0xFF191E28), Color(0xFF10141B)), startY = dockTop, endY = dockTop + 50f),
    )
    drawPath(dockPath, Color(0xFF364154), style = Stroke(1.2f))

    val centerY = dockTop + 25f
    val fontSize = 11.4f
    val accent = if (isPs5) GamepadPalette.Ps5Blue else GamepadPalette.Ps4Cyan
    val isXboxPcMode = state.playstationPcMode == com.rrr.app.ui.PlayStationPcMode.XBOX
    val pcModeAccent = if (isXboxPcMode) GamepadPalette.XboxGreen else accent
    val batteryLabel = if (state.batteryPercent >= 0) {
        if (isPs5) "BAT. ${state.batteryPercent}%" else "${state.batteryPercent}% bat."
    } else {
        if (isPs5) "BAT. —%" else "—% bat."
    }

    drawDesignText(
        textMeasurer, density,
        text = batteryLabel,
        center = Offset(156f, centerY),
        sizeUnits = fontSize,
        color = GamepadPalette.TextSecondary,
        weight = FontWeight.Medium,
    )
    drawLine(Color(0xFF384255), Offset(204f, dockTop + 13f), Offset(204f, dockTop + 37f), 1.1f)

    drawDesignText(
        textMeasurer, density,
        text = if (isPs5) "${state.linkLabel} ${state.latencyText}" else "${state.linkLabel}: ${state.latencyText}",
        center = Offset(251f, centerY),
        sizeUnits = fontSize,
        color = GamepadPalette.TextPrimary.copy(alpha = 0.88f),
        weight = FontWeight.Medium,
    )
    drawLine(Color(0xFF384255), Offset(298f, dockTop + 13f), Offset(298f, dockTop + 37f), 1.1f)

    drawDesignText(
        textMeasurer, density,
        text = "Clavier / Souris",
        center = Offset(366f, centerY),
        sizeUnits = fontSize,
        color = if (state.keyboardZonePressed) Color.White else GamepadPalette.TextSecondary,
        weight = FontWeight.Medium,
    )
    drawLine(Color(0xFF384255), Offset(434f, dockTop + 13f), Offset(434f, dockTop + 37f), 1.1f)

    // Pilule de bascule « Mode PC : PlayStation » ↔ « Mode PC : Xbox »
    val pcModeRect = Rect(444f, dockTop + 10f, 638f, dockTop + 40f)
    drawRoundRect(
        color = when {
            state.pcModeZonePressed -> pcModeAccent.copy(alpha = 0.30f)
            isXboxPcMode -> Color(0xFF10281B)
            else -> Color(0xFF101824)
        },
        topLeft = pcModeRect.topLeft,
        size = pcModeRect.size,
        cornerRadius = CornerRadius(15f),
    )
    drawRoundRect(
        color = if (state.pcModeZonePressed) pcModeAccent else pcModeAccent.copy(alpha = 0.78f),
        topLeft = pcModeRect.topLeft,
        size = pcModeRect.size,
        cornerRadius = CornerRadius(15f),
        style = Stroke(1.1f),
    )
    drawDesignText(
        textMeasurer, density,
        text = state.playstationPcMode.pillLabel,
        center = pcModeRect.center,
        sizeUnits = 10.6f,
        color = if (state.pcModeZonePressed) Color.White else pcModeAccent,
        weight = FontWeight.SemiBold,
    )
    drawLine(Color(0xFF384255), Offset(646f, dockTop + 13f), Offset(646f, dockTop + 37f), 1.1f)

    val custRect = Rect(654f, dockTop + 10f, 766f, dockTop + 40f)
    drawRoundRect(
        color = if (state.customizeZonePressed) accent.copy(alpha = 0.28f) else Color(0xFF101824),
        topLeft = custRect.topLeft,
        size = custRect.size,
        cornerRadius = CornerRadius(15f),
    )
    drawRoundRect(
        color = if (state.customizeZonePressed) accent else accent.copy(alpha = 0.72f),
        topLeft = custRect.topLeft,
        size = custRect.size,
        cornerRadius = CornerRadius(15f),
        style = Stroke(1.1f),
    )
    drawDesignText(
        textMeasurer, density,
        text = "Personnaliser",
        center = custRect.center,
        sizeUnits = 11.0f,
        color = if (state.customizeZonePressed) Color.White else accent,
        weight = FontWeight.SemiBold,
    )
    drawLine(Color(0xFF384255), Offset(774f, dockTop + 13f), Offset(774f, dockTop + 37f), 1.1f)

    // Disconnect pill (outlined dark-red pill on PS4; crisp red text on PS5)
    if (!isPs5) {
        val discRect = Rect(784f, dockTop + 10f, 882f, dockTop + 40f)
        drawRoundRect(
            color = if (state.disconnectZonePressed) Color(0xFF441B20) else GamepadPalette.DisconnectBg,
            topLeft = discRect.topLeft,
            size = discRect.size,
            cornerRadius = CornerRadius(6f),
        )
        drawRoundRect(
            color = if (state.disconnectZonePressed) GamepadPalette.DisconnectRed else GamepadPalette.DisconnectBorder,
            topLeft = discRect.topLeft,
            size = discRect.size,
            cornerRadius = CornerRadius(6f),
            style = Stroke(1.1f),
        )
    }
    drawDesignText(
        textMeasurer, density,
        text = "Disconnect",
        center = Offset(833f, centerY),
        sizeUnits = fontSize,
        color = if (state.disconnectZonePressed) Color(0xFFFF8080) else GamepadPalette.DisconnectRed,
        weight = FontWeight.SemiBold,
    )
}

// ─────────────────────────────────────────────────────────────────────────────
// Sculpted Shoulder Trigger Shapes (PS4 & PS5)
// ─────────────────────────────────────────────────────────────────────────────

private fun ps4OuterTriggerLeft(lw: Float) = Path().apply {
    moveTo(156f - lw, 68f)
    cubicTo(156f - lw, 52f, 144f - lw, 46f, 126f - lw, 48f)
    cubicTo(90f - lw, 54f, 60f - lw, 84f, 52f - lw, 124f)
    cubicTo(49f - lw, 138f, 62f - lw, 146f, 76f - lw, 138f)
    cubicTo(96f - lw, 124f, 124f - lw, 118f, 144f - lw, 116f)
    cubicTo(152f - lw, 115f, 156f - lw, 108f, 156f - lw, 98f)
    close()
}

private fun ps4InnerTriggerLeft(lw: Float) = Path().apply {
    moveTo(170f - lw, 62f)
    cubicTo(170f - lw, 50f, 178f - lw, 46f, 190f - lw, 46f)
    lineTo(260f - lw, 46f)
    cubicTo(274f - lw, 46f, 280f - lw, 54f, 276f - lw, 68f)
    lineTo(266f - lw, 104f)
    cubicTo(262f - lw, 116f, 254f - lw, 120f, 240f - lw, 119f)
    lineTo(186f - lw, 116f)
    cubicTo(174f - lw, 115f, 170f - lw, 108f, 170f - lw, 96f)
    close()
}

private fun ps4InnerTriggerRight(rw: Float) = Path().apply {
    moveTo(830f + rw, 62f)
    cubicTo(830f + rw, 50f, 822f + rw, 46f, 810f + rw, 46f)
    lineTo(740f + rw, 46f)
    cubicTo(726f + rw, 46f, 720f + rw, 54f, 724f + rw, 68f)
    lineTo(734f + rw, 104f)
    cubicTo(738f + rw, 116f, 746f + rw, 120f, 760f + rw, 119f)
    lineTo(814f + rw, 116f)
    cubicTo(826f + rw, 115f, 830f + rw, 108f, 830f + rw, 96f)
    close()
}

private fun ps4OuterTriggerRight(rw: Float) = Path().apply {
    moveTo(844f + rw, 68f)
    cubicTo(844f + rw, 52f, 856f + rw, 46f, 874f + rw, 48f)
    cubicTo(910f + rw, 54f, 940f + rw, 84f, 948f + rw, 124f)
    cubicTo(951f + rw, 138f, 938f + rw, 146f, 924f + rw, 138f)
    cubicTo(904f + rw, 124f, 876f + rw, 118f, 856f + rw, 116f)
    cubicTo(848f + rw, 115f, 844f + rw, 108f, 844f + rw, 98f)
    close()
}

private fun ps5OuterTriggerLeft(lw: Float) = Path().apply {
    moveTo(46f - lw, 94f)
    cubicTo(46f - lw, 56f, 64f - lw, 44f, 98f - lw, 44f)
    lineTo(144f - lw, 44f)
    cubicTo(154f - lw, 44f, 158f - lw, 50f, 158f - lw, 60f)
    lineTo(158f - lw, 98f)
    cubicTo(158f - lw, 108f, 152f - lw, 112f, 140f - lw, 114f)
    cubicTo(106f - lw, 118f, 80f - lw, 126f, 60f - lw, 138f)
    cubicTo(50f - lw, 142f, 46f - lw, 134f, 46f - lw, 118f)
    close()
}

private fun ps5InnerTriggerLeft(lw: Float) = Path().apply {
    moveTo(168f - lw, 58f)
    cubicTo(168f - lw, 48f, 174f - lw, 44f, 186f - lw, 44f)
    lineTo(270f - lw, 44f)
    cubicTo(282f - lw, 44f, 288f - lw, 50f, 284f - lw, 62f)
    lineTo(274f - lw, 94f)
    cubicTo(270f - lw, 104f, 260f - lw, 108f, 246f - lw, 110f)
    lineTo(186f - lw, 114f)
    cubicTo(174f - lw, 115f, 168f - lw, 108f, 168f - lw, 96f)
    close()
}

private fun ps5InnerTriggerRight(rw: Float) = Path().apply {
    moveTo(832f + rw, 58f)
    cubicTo(832f + rw, 48f, 826f + rw, 44f, 814f + rw, 44f)
    lineTo(730f + rw, 44f)
    cubicTo(718f + rw, 44f, 712f + rw, 50f, 716f + rw, 62f)
    lineTo(726f + rw, 94f)
    cubicTo(730f + rw, 104f, 740f + rw, 108f, 754f + rw, 110f)
    lineTo(814f + rw, 114f)
    cubicTo(826f + rw, 115f, 832f + rw, 108f, 832f + rw, 96f)
    close()
}

private fun ps5OuterTriggerRight(rw: Float) = Path().apply {
    moveTo(954f + rw, 94f)
    cubicTo(954f + rw, 56f, 936f + rw, 44f, 902f + rw, 44f)
    lineTo(856f + rw, 44f)
    cubicTo(846f + rw, 44f, 842f + rw, 50f, 842f + rw, 60f)
    lineTo(842f + rw, 98f)
    cubicTo(842f + rw, 108f, 848f + rw, 112f, 860f + rw, 114f)
    cubicTo(894f + rw, 118f, 920f + rw, 126f, 940f + rw, 138f)
    cubicTo(950f + rw, 142f, 954f + rw, 134f, 954f + rw, 118f)
    close()
}
