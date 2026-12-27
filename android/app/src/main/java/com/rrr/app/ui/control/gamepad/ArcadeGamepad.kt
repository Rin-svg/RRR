package com.rrr.app.ui.control.gamepad

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import com.rrr.app.emulation.ArcadeStick
import com.rrr.app.emulation.GamepadButton
import com.rrr.app.ui.ArcadeProfile
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Manette arcade (stick de combat) : levier numérique 8 directions sur porte octogonale
 * avec butées et 8 boutons néon (X, Y, RB, LB / A, B, RT, LT), bandeau haut avec
 * SELECT / SHARE, START / OPTIONS, AUDIO, sélecteur de profil XBOX / PS4 et état de la liaison.
 * Toutes les coordonnées sont dans l'espace design 1000 x 540, comme les autres manettes.
 */
private object ArcadeLayout {
    val Panel = Rect(28f, 84f, 971f, 486f)

    val LeverCenter = Offset(238f, 297f)
    const val LeverRadius = 116f
    const val GateApothem = 106f
    const val InnerGateApothem = 97f
    const val DishRadius = 68f
    const val BallRadius = 40f
    const val BallTravel = 26f
    const val LabelRadius = 152f
    const val OuterRingRadius = 158f

    val SelectPill = Rect(140f, 24f, 268f, 54f)
    val StartPill = Rect(276f, 24f, 404f, 54f)
    val AudioPill = Rect(412f, 24f, 504f, 54f)
    val Ps4Pill = Rect(512f, 24f, 576f, 54f)
    val Ps5Pill = Rect(584f, 24f, 648f, 54f)
    val DesktopPill = Rect(656f, 24f, 818f, 54f)
    val StatusPill = Rect(866f, 24f, 976f, 54f)

    val OpenKeyboardPill = Rect(130f, 490f, 466f, 538f)
    val CustomizePill = Rect(470f, 490f, 700f, 538f)
    val DisconnectPill = Rect(704f, 490f, 870f, 538f)

    const val ButtonRadius = 50f

    data class ArcadeButtonSpec(
        val button: GamepadButton,
        val center: Offset,
        val color: Color,
        val label: String,
        val labelColor: Color,
    )

    val buttons = listOf(
        ArcadeButtonSpec(GamepadButton.X, Offset(535f, 264f), GamepadPalette.ArcadeX, "X", Color(0xFF7FC2FF)),
        ArcadeButtonSpec(GamepadButton.Y, Offset(640f, 219f), GamepadPalette.ArcadeY, "Y", Color(0xFFFFD35C)),
        ArcadeButtonSpec(GamepadButton.RB, Offset(762f, 219f), GamepadPalette.ArcadeRB, "RB", Color(0xFFC9A5FF)),
        ArcadeButtonSpec(GamepadButton.LB, Offset(887f, 219f), GamepadPalette.ArcadeLB, "LB", Color(0xFF6FE6D6)),
        ArcadeButtonSpec(GamepadButton.A, Offset(513f, 390f), GamepadPalette.ArcadeA, "A", Color(0xFF7CF29B)),
        ArcadeButtonSpec(GamepadButton.B, Offset(626f, 344f), GamepadPalette.ArcadeB, "B", Color(0xFFFF8080)),
        ArcadeButtonSpec(GamepadButton.RT, Offset(739f, 344f), GamepadPalette.ArcadeRT, "RT", Color(0xFFFFB05C)),
        ArcadeButtonSpec(GamepadButton.LT, Offset(864f, 344f), GamepadPalette.ArcadeLT, "LT", Color(0xFF7FD8FF)),
    )

    /** Repères autour de la porte, dans l'ordre des secteurs de [ArcadeStick.octantOf] (0 = Est). */
    val directionLabels = listOf("E", "SE", "S", "SW", "W", "NW", "N", "NE")
}

fun buildArcadeHitZones(): List<HitZone> = buildList {
    add(HitZone.RectButton(GamepadButton.BACK, ArcadeLayout.SelectPill))
    add(HitZone.RectButton(GamepadButton.START, ArcadeLayout.StartPill))
    add(HitZone.ToggleGameAudioRect(ArcadeLayout.AudioPill))
    add(HitZone.RedirectArcade(ArcadeRedirectTarget.PS4, ArcadeLayout.Ps4Pill))
    add(HitZone.RedirectArcade(ArcadeRedirectTarget.PS5, ArcadeLayout.Ps5Pill))
    add(HitZone.RedirectArcade(ArcadeRedirectTarget.DESKTOP, ArcadeLayout.DesktopPill))
    add(
        HitZone.Stick(
            isLeft = true,
            center = ArcadeLayout.LeverCenter,
            radius = ArcadeLayout.LeverRadius,
        ),
    )
    ArcadeLayout.buttons.forEach { spec ->
        add(HitZone.Button(button = spec.button, center = spec.center, radius = ArcadeLayout.ButtonRadius))
    }
    add(HitZone.OpenKeyboard(ArcadeLayout.OpenKeyboardPill, priority = 25))
    add(HitZone.Customize(ArcadeLayout.CustomizePill, priority = 25))
    add(HitZone.Disconnect(ArcadeLayout.DisconnectPill, priority = 25))
}

/** Emprises visuelles exactes des 9 éléments éditables du stick arcade. */
internal fun buildArcadeControlGeometries(): Map<GamepadControlId, GamepadControlGeometry> {
    val result = LinkedHashMap<GamepadControlId, GamepadControlGeometry>()
    fun circleBounds(center: Offset, radius: Float) =
        Rect(center.x - radius, center.y - radius, center.x + radius, center.y + radius)
    val leverBounds = circleBounds(ArcadeLayout.LeverCenter, ArcadeLayout.OuterRingRadius)
    result[GamepadControlId.LEFT_STICK] = GamepadControlGeometry(
        id = GamepadControlId.LEFT_STICK,
        pivot = leverBounds.center,
        baseBounds = leverBounds,
    )
    ArcadeLayout.buttons.forEach { spec ->
        val id = when (spec.button) {
            GamepadButton.X -> GamepadControlId.ARCADE_X
            GamepadButton.Y -> GamepadControlId.ARCADE_Y
            GamepadButton.RB -> GamepadControlId.ARCADE_RB
            GamepadButton.LB -> GamepadControlId.ARCADE_LB
            GamepadButton.A -> GamepadControlId.ARCADE_A
            GamepadButton.B -> GamepadControlId.ARCADE_B
            GamepadButton.RT -> GamepadControlId.ARCADE_RT
            GamepadButton.LT -> GamepadControlId.ARCADE_LT
            else -> null
        } ?: return@forEach
        val bounds = circleBounds(spec.center, ArcadeLayout.ButtonRadius)
        result[id] = GamepadControlGeometry(id = id, pivot = bounds.center, baseBounds = bounds)
    }
    return result
}

fun DrawScope.drawArcadeGamepad(
    viewport: GamepadViewport,
    state: GamepadVisualState,
    textMeasurer: TextMeasurer,
    density: Density,
    layout: GamepadLayoutConfig = GamepadLayoutConfig.EMPTY,
    geometries: Map<GamepadControlId, GamepadControlGeometry> = emptyMap(),
) {
    drawRect(
        color = Color(0xFF05080C),
        topLeft = Offset(viewport.designMinX, viewport.designMinY),
        size = Size(viewport.designMaxX - viewport.designMinX, viewport.designMaxY - viewport.designMinY),
    )
    drawArcadePanel()
    drawArcadeTopBar(state, textMeasurer, density)
    drawEditableControl(GamepadControlId.LEFT_STICK, geometries, layout) {
        drawArcadeLever(state, textMeasurer, density)
    }
    ArcadeLayout.buttons.forEach { spec ->
        val pressed = when (spec.button) {
            GamepadButton.LT -> state.leftTrigger >= 0.5f
            GamepadButton.RT -> state.rightTrigger >= 0.5f
            else -> spec.button in state.heldButtons
        }
        val id = when (spec.button) {
            GamepadButton.X -> GamepadControlId.ARCADE_X
            GamepadButton.Y -> GamepadControlId.ARCADE_Y
            GamepadButton.RB -> GamepadControlId.ARCADE_RB
            GamepadButton.LB -> GamepadControlId.ARCADE_LB
            GamepadButton.A -> GamepadControlId.ARCADE_A
            GamepadButton.B -> GamepadControlId.ARCADE_B
            GamepadButton.RT -> GamepadControlId.ARCADE_RT
            GamepadButton.LT -> GamepadControlId.ARCADE_LT
            else -> null
        }
        if (id != null) {
            drawEditableControl(id, geometries, layout) {
                drawArcadeButton(spec, pressed, textMeasurer, density)
            }
        } else {
            drawArcadeButton(spec, pressed, textMeasurer, density)
        }
    }
    drawArcadeBottomDock(state, textMeasurer, density)
}

// ─────────────────────────────────────────────────────────────────────────────
// Panneau principal
// ─────────────────────────────────────────────────────────────────────────────

private fun DrawScope.drawArcadePanel() {
    val rect = ArcadeLayout.Panel
    val shape = CornerRadius(26f)
    drawRoundRect(
        brush = Brush.verticalGradient(
            listOf(Color(0xFF0D141A), Color(0xFF0A0E12), Color(0xFF080B0F)),
            startY = rect.top,
            endY = rect.bottom,
        ),
        topLeft = rect.topLeft,
        size = rect.size,
        cornerRadius = shape,
    )
    // Quadrillage discret
    val grid = Color(0xFF19222B)
    listOf(120f, 360f, 600f, 840f).forEach { x ->
        drawLine(grid, Offset(x, rect.top + 2f), Offset(x, rect.bottom - 2f), 1.2f)
    }
    listOf(200f, 340f, 460f).forEach { y ->
        drawLine(grid, Offset(rect.left + 2f, y), Offset(rect.right - 2f, y), 1.2f)
    }
    drawRoundRect(
        color = Color(0xFF27313C),
        topLeft = rect.topLeft,
        size = rect.size,
        cornerRadius = shape,
        style = Stroke(1.6f),
    )
}

// ─────────────────────────────────────────────────────────────────────────────
// Bandeau haut
// ─────────────────────────────────────────────────────────────────────────────

private fun DrawScope.drawArcadeTopBar(
    state: GamepadVisualState,
    textMeasurer: TextMeasurer,
    density: Density,
) {
    val textColor = Color(0xFFCEDBE7)
    val iconColor = Color(0xFFB9C8D6)

    // Logo RRR + témoin lumineux
    drawDesignText(
        textMeasurer, density, "RRR", Offset(32f, 38f), 30f, Color(0xFF45E3D5),
        weight = FontWeight.Bold, letterSpacingUnits = 1.2f, anchorStart = true,
    )
    drawGlowCircle(Offset(120f, 40f), 5.5f, GamepadPalette.ArcadeTeal, coreWidth = 2.4f, intensity = 1.0f, brightCore = true)

    // SELECT -> BACK (libellé compact)
    val selectPressed = GamepadButton.BACK in state.heldButtons
    drawArcadePill(ArcadeLayout.SelectPill, selectPressed, GamepadPalette.ArcadeTeal)
    drawSelectIcon(Offset(158f, 39f), if (selectPressed) Color.White else iconColor)
    drawDesignText(
        textMeasurer, density, "SELECT", Offset(170f, 39f), 11.5f, textColor,
        weight = FontWeight.SemiBold, letterSpacingUnits = 0.3f, anchorStart = true,
    )

    // START -> START
    val startPressed = GamepadButton.START in state.heldButtons
    drawArcadePill(ArcadeLayout.StartPill, startPressed, GamepadPalette.ArcadeTeal)
    drawPlayIcon(Offset(294f, 39f), if (startPressed) Color.White else iconColor)
    drawDesignText(
        textMeasurer, density, "START", Offset(306f, 39f), 11.5f, textColor,
        weight = FontWeight.SemiBold, letterSpacingUnits = 0.3f, anchorStart = true,
    )

    // AUDIO (retour audio du PC, comme le bouton MUTE des manettes)
    drawArcadePill(ArcadeLayout.AudioPill, state.gameAudioActive, GamepadPalette.ArcadeTeal)
    drawSpeakerIcon(Offset(430f, 39f), if (state.gameAudioActive) GamepadPalette.ArcadeTeal else iconColor)
    drawDesignText(
        textMeasurer, density, "AUDIO", Offset(443f, 39f), 11.5f,
        if (state.gameAudioActive) GamepadPalette.ArcadeTeal else textColor,
        weight = FontWeight.SemiBold, letterSpacingUnits = 0.3f, anchorStart = true,
    )

    // Boutons compacts de redirection directe : PS4, PS5, Clavier / Souris.
    drawArcadeRedirectPill(ArcadeLayout.Ps4Pill, "PS4", textMeasurer, density)
    drawArcadeRedirectPill(ArcadeLayout.Ps5Pill, "PS5", textMeasurer, density)
    drawArcadeRedirectPill(ArcadeLayout.DesktopPill, "CLAVIER / SOURIS", textMeasurer, density, sizeUnits = 10.5f)

    // État de la liaison : batterie du téléphone + icône du transport
    drawArcadePill(ArcadeLayout.StatusPill, false, GamepadPalette.ArcadeTeal)
    drawBatteryIcon(Offset(892f, 39f), state.batteryPercent, state.isCharging)
    when (state.linkLabel) {
        "RFCOMM" -> drawBluetoothIcon(Offset(942f, 39f), 15f, iconColor)
        "USB" -> drawUsbIcon(Offset(942f, 39f), 15f, iconColor)
        else -> drawWifiIcon(Offset(942f, 39f), 15f, iconColor)
    }
}

private fun DrawScope.drawArcadeRedirectPill(
    rect: Rect,
    label: String,
    textMeasurer: TextMeasurer,
    density: Density,
    sizeUnits: Float = 11.5f,
) {
    drawArcadePill(rect, false, GamepadPalette.ArcadeTeal)
    drawDesignText(
        textMeasurer, density, label, rect.center, sizeUnits, Color(0xFFD6E4F0),
        weight = FontWeight.SemiBold, letterSpacingUnits = 0.2f,
    )
}

private fun DrawScope.drawArcadeBottomDock(
    state: GamepadVisualState,
    textMeasurer: TextMeasurer,
    density: Density,
) {
    val dock = Rect(28f, 486f, 971f, 540f)
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFF141C22), Color(0xFF0A0E12)), startY = dock.top, endY = dock.bottom),
        topLeft = dock.topLeft,
        size = dock.size,
        cornerRadius = CornerRadius(18f),
    )
    drawRoundRect(
        color = Color(0xFF27313C),
        topLeft = dock.topLeft,
        size = dock.size,
        cornerRadius = CornerRadius(18f),
        style = Stroke(1.2f),
    )

    // Clavier / Souris (raccourci dock, comme les manettes natives)
    val kbRect = ArcadeLayout.OpenKeyboardPill
    drawRoundRect(
        color = if (state.keyboardZonePressed) Color(0xFF1A433B) else Color(0xFF102421),
        topLeft = kbRect.topLeft,
        size = kbRect.size,
        cornerRadius = CornerRadius(20f),
    )
    drawRoundRect(
        color = if (state.keyboardZonePressed) Color.White else GamepadPalette.ArcadeTeal.copy(alpha = 0.72f),
        topLeft = kbRect.topLeft,
        size = kbRect.size,
        cornerRadius = CornerRadius(20f),
        style = Stroke(1.1f),
    )
    drawDesignText(
        textMeasurer, density, "CLAVIER / SOURIS", kbRect.center, 11.2f,
        if (state.keyboardZonePressed) Color.White else GamepadPalette.ArcadeTeal,
        weight = FontWeight.SemiBold, letterSpacingUnits = 0.2f,
    )

    // Personnaliser
    val custRect = ArcadeLayout.CustomizePill
    drawRoundRect(
        color = if (state.customizeZonePressed) Color(0xFF1A433B) else Color(0xFF102421),
        topLeft = custRect.topLeft,
        size = custRect.size,
        cornerRadius = CornerRadius(20f),
    )
    drawRoundRect(
        color = if (state.customizeZonePressed) Color.White else GamepadPalette.ArcadeTeal.copy(alpha = 0.72f),
        topLeft = custRect.topLeft,
        size = custRect.size,
        cornerRadius = CornerRadius(20f),
        style = Stroke(1.1f),
    )
    drawDesignText(
        textMeasurer, density, "Personnaliser", custRect.center, 11.4f,
        if (state.customizeZonePressed) Color.White else GamepadPalette.ArcadeTeal,
        weight = FontWeight.SemiBold,
    )

    // Déconnexion
    val discRect = ArcadeLayout.DisconnectPill
    drawRoundRect(
        color = if (state.disconnectZonePressed) Color(0xFF3A1A1F) else Color(0xFF231317),
        topLeft = discRect.topLeft,
        size = discRect.size,
        cornerRadius = CornerRadius(20f),
    )
    drawRoundRect(
        color = if (state.disconnectZonePressed) Color(0xFFFF8282) else Color(0xFF7D2E33),
        topLeft = discRect.topLeft,
        size = discRect.size,
        cornerRadius = CornerRadius(20f),
        style = Stroke(1.1f),
    )
    drawDesignText(
        textMeasurer, density, "DISCONNECT", discRect.center, 11.2f,
        if (state.disconnectZonePressed) Color(0xFFFF8282) else GamepadPalette.DisconnectRed,
        weight = FontWeight.SemiBold,
    )
}

// ─────────────────────────────────────────────────────────────────────────────
// Bouton DISCONNECT (comme sur les manettes Xbox et PlayStation)
// ─────────────────────────────────────────────────────────────────────────────

private fun DrawScope.drawArcadeDisconnectButton(
    state: GamepadVisualState,
    textMeasurer: TextMeasurer,
    density: Density,
) {
    val rect = ArcadeLayout.DisconnectPill
    val radius = CornerRadius(rect.height / 2f)
    val pressed = state.disconnectZonePressed
    val accent = if (pressed) Color(0xFFFF8282) else GamepadPalette.DisconnectRed

    if (pressed) {
        drawGlowRoundRect(rect.topLeft, rect.size, rect.height / 2f, GamepadPalette.DisconnectRed, coreWidth = 1.6f, intensity = 1.15f)
    }
    drawRoundRect(
        color = if (pressed) Color(0xFF441B20) else GamepadPalette.DisconnectBg,
        topLeft = rect.topLeft,
        size = rect.size,
        cornerRadius = radius,
    )
    drawRoundRect(
        color = if (pressed) GamepadPalette.DisconnectRed else GamepadPalette.DisconnectBorder,
        topLeft = rect.topLeft,
        size = rect.size,
        cornerRadius = radius,
        style = Stroke(1.4f),
    )

    val cy = rect.center.y
    // Icône d'alimentation
    val iconCenter = Offset(rect.left + 28f, cy)
    drawArc(
        color = accent,
        startAngle = -55f,
        sweepAngle = 290f,
        useCenter = false,
        topLeft = Offset(iconCenter.x - 6.5f, iconCenter.y - 5.5f),
        size = Size(13f, 13f),
        style = Stroke(width = 1.8f, cap = StrokeCap.Round),
    )
    drawLine(
        color = accent,
        start = Offset(iconCenter.x, iconCenter.y - 8.5f),
        end = Offset(iconCenter.x, iconCenter.y - 0.5f),
        strokeWidth = 1.8f,
        cap = StrokeCap.Round,
    )
    drawDesignText(
        textMeasurer, density, "DISCONNECT", Offset(rect.left + 42f, cy), 12.5f, accent,
        weight = FontWeight.SemiBold, letterSpacingUnits = 0.4f, anchorStart = true,
    )
}

private fun DrawScope.drawArcadePill(rect: Rect, active: Boolean, accent: Color) {
    val radius = CornerRadius(rect.height / 2f)
    drawRoundRect(
        color = Color(0x55000000),
        topLeft = Offset(rect.left, rect.top + 2f),
        size = rect.size,
        cornerRadius = radius,
    )
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = if (active) {
                listOf(accent.copy(alpha = 0.34f), Color(0xFF111A1E))
            } else {
                listOf(Color(0xFF1B232B), Color(0xFF0D1116))
            },
            startY = rect.top,
            endY = rect.bottom,
        ),
        topLeft = rect.topLeft,
        size = rect.size,
        cornerRadius = radius,
    )
    drawRoundRect(
        color = if (active) accent.copy(alpha = 0.9f) else Color(0xFF2E3742),
        topLeft = rect.topLeft,
        size = rect.size,
        cornerRadius = radius,
        style = Stroke(1.4f),
    )
}

private fun DrawScope.drawSelectIcon(center: Offset, color: Color) {
    // Deux carrés superposés (copier / partager)
    drawRoundRect(
        color = color,
        topLeft = Offset(center.x - 8f, center.y - 6.5f),
        size = Size(10f, 10f),
        cornerRadius = CornerRadius(2.4f),
        style = Stroke(1.6f),
    )
    drawRoundRect(
        color = Color(0xFF12171D),
        topLeft = Offset(center.x - 3f, center.y - 2.5f),
        size = Size(10f, 10f),
        cornerRadius = CornerRadius(2.4f),
    )
    drawRoundRect(
        color = color,
        topLeft = Offset(center.x - 3f, center.y - 2.5f),
        size = Size(10f, 10f),
        cornerRadius = CornerRadius(2.4f),
        style = Stroke(1.6f),
    )
}

private fun DrawScope.drawPlayIcon(center: Offset, color: Color) {
    val path = Path().apply {
        moveTo(center.x - 4.5f, center.y - 6.5f)
        lineTo(center.x + 6f, center.y)
        lineTo(center.x - 4.5f, center.y + 6.5f)
        close()
    }
    drawPath(path, color)
}

private fun DrawScope.drawSpeakerIcon(center: Offset, color: Color) {
    val cone = Path().apply {
        moveTo(center.x - 8f, center.y - 2.6f)
        lineTo(center.x - 4f, center.y - 2.6f)
        lineTo(center.x + 1f, center.y - 7f)
        lineTo(center.x + 1f, center.y + 7f)
        lineTo(center.x - 4f, center.y + 2.6f)
        lineTo(center.x - 8f, center.y + 2.6f)
        close()
    }
    drawPath(cone, color)
    listOf(5.5f, 9.5f).forEach { r ->
        drawArc(
            color = color,
            startAngle = -42f,
            sweepAngle = 84f,
            useCenter = false,
            topLeft = Offset(center.x + 2f - r, center.y - r),
            size = Size(r * 2f, r * 2f),
            style = Stroke(width = 1.7f, cap = StrokeCap.Round),
        )
    }
}

private fun DrawScope.drawPersonIcon(center: Offset, color: Color) {
    drawCircle(color, 3.4f, Offset(center.x, center.y - 4.2f))
    drawArc(
        color = color,
        startAngle = 190f,
        sweepAngle = 160f,
        useCenter = false,
        topLeft = Offset(center.x - 6.4f, center.y - 0.6f),
        size = Size(12.8f, 12.8f),
        style = Stroke(width = 2.2f, cap = StrokeCap.Round),
    )
}

private fun DrawScope.drawBatteryIcon(center: Offset, percent: Int, charging: Boolean) {
    val bodyColor = Color(0xFFB9C8D6)
    drawRoundRect(
        color = bodyColor,
        topLeft = Offset(center.x - 12f, center.y - 5.5f),
        size = Size(19f, 11f),
        cornerRadius = CornerRadius(3f),
        style = Stroke(1.6f),
    )
    drawRoundRect(
        color = bodyColor,
        topLeft = Offset(center.x + 8f, center.y - 2.5f),
        size = Size(2.6f, 5f),
        cornerRadius = CornerRadius(1.2f),
    )
    val level = (percent.coerceIn(0, 100) / 100f)
    if (level > 0f) {
        val fillColor = if (charging || level > 0.2f) GamepadPalette.ArcadeTeal else Color(0xFFE05252)
        drawRoundRect(
            color = fillColor,
            topLeft = Offset(center.x - 9.6f, center.y - 3.2f),
            size = Size(14.2f * level, 6.4f),
            cornerRadius = CornerRadius(1.6f),
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Levier arcade
// ─────────────────────────────────────────────────────────────────────────────

private fun DrawScope.drawArcadeLever(
    state: GamepadVisualState,
    textMeasurer: TextMeasurer,
    density: Density,
) {
    val center = ArcadeLayout.LeverCenter
    val stick = state.leftStick
    val octant = if (hypot(stick.x, stick.y) >= 0.5f) ArcadeStick.octantOf(stick.x, stick.y) else -1
    val engaged = octant >= 0
    val accent = GamepadPalette.ArcadeTeal

    // Anneau extérieur fin
    drawCircle(Color(0xFF232C35), ArcadeLayout.OuterRingRadius, center, style = Stroke(1.6f))

    // Repères N / NE / E / ... autour de la porte
    ArcadeLayout.directionLabels.forEachIndexed { index, label ->
        val angle = index * (PI / 4.0)
        val dir = Offset(cos(angle).toFloat(), sin(angle).toFloat())
        val highlight = index == octant
        val cardinal = index % 2 == 0
        val color = when {
            highlight -> Color(0xFF6FF5E6)
            cardinal -> Color(0xFFC6D3E0)
            else -> Color(0xFF7E92A4)
        }
        drawDesignText(
            textMeasurer,
            density,
            label,
            center + dir * ArcadeLayout.LabelRadius,
            sizeUnits = if (cardinal) 16f else 13f,
            color = color,
            weight = FontWeight.Bold,
            letterSpacingUnits = 0.6f,
        )
    }

    // Porte octogonale : plateau, liseré lumineux teal, rainure et plateau interne
    val gate = octagonPath(center, ArcadeLayout.GateApothem)
    drawPath(
        gate,
        brush = Brush.radialGradient(
            listOf(Color(0xFF232B34), Color(0xFF161C23), Color(0xFF10151B)),
            center = center,
            radius = ArcadeLayout.GateApothem * 1.15f,
        ),
    )
    val glow = if (engaged) 1.35f else 1.0f
    drawPath(gate, accent.copy(alpha = 0.10f * glow), style = Stroke(22f, join = StrokeJoin.Round))
    drawPath(gate, accent.copy(alpha = 0.22f * glow), style = Stroke(10f, join = StrokeJoin.Round))
    drawPath(gate, accent, style = Stroke(3.2f * glow, join = StrokeJoin.Round))
    drawPath(gate, lerpColor(accent, Color.White, 0.45f), style = Stroke(1.4f, join = StrokeJoin.Round))

    val innerGate = octagonPath(center, ArcadeLayout.InnerGateApothem)
    drawPath(
        innerGate,
        brush = Brush.radialGradient(
            listOf(Color(0xFF1E252D), Color(0xFF12171D)),
            center = center,
            radius = ArcadeLayout.InnerGateApothem * 1.1f,
        ),
    )
    drawPath(innerGate, Color(0xFF0A0D11), style = Stroke(4f, join = StrokeJoin.Round))
    drawPath(innerGate, Color(0xFF38424D), style = Stroke(1.6f, join = StrokeJoin.Round))

    // Cuvette du levier
    drawCircle(
        brush = Brush.radialGradient(
            listOf(Color(0xFF171D24), Color(0xFF0B0E12)),
            center = Offset(center.x, center.y - 10f),
            radius = ArcadeLayout.DishRadius * 1.5f,
        ),
        radius = ArcadeLayout.DishRadius,
        center = center,
    )
    drawCircle(Color(0xFF2D3742), ArcadeLayout.DishRadius, center, style = Stroke(2f))

    // Butées des 8 directions (microswitchs)
    ArcadeLayout.directionLabels.indices.forEach { index ->
        val angle = index * (PI / 4.0)
        val dir = Offset(cos(angle).toFloat(), sin(angle).toFloat())
        val highlight = index == octant
        drawLine(
            color = if (highlight) Color(0xFF7FF7E8) else Color(0xFF5E707F),
            start = center + dir * 78f,
            end = center + dir * 92f,
            strokeWidth = if (highlight) 3.6f else 2.6f,
            cap = StrokeCap.Round,
        )
    }

    // Levier : ombre, tige et boule (décalés selon la direction tenue)
    val ball = Offset(center.x + stick.x * ArcadeLayout.BallTravel, center.y + stick.y * ArcadeLayout.BallTravel)
    drawOval(
        color = Color(0xBB030507),
        topLeft = Offset(center.x - 36f, center.y - 12f),
        size = Size(72f, 30f),
    )
    drawLine(Color(0xFF090C10), center, ball, strokeWidth = 18f, cap = StrokeCap.Round)
    drawLine(Color(0xFF232A33), Offset(center.x - 2f, center.y - 2f), Offset(ball.x - 2f, ball.y - 2f), strokeWidth = 9f, cap = StrokeCap.Round)
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(Color(0xFF8B96A4), Color(0xFF3D4550), Color(0xFF13171C)),
            center = Offset(ball.x - 13f, ball.y - 15f),
            radius = ArcadeLayout.BallRadius * 1.55f,
        ),
        radius = ArcadeLayout.BallRadius,
        center = ball,
    )
    drawCircle(Color(0xFF0A0D10), ArcadeLayout.BallRadius, ball, style = Stroke(1.6f))
    // Reflet spéculaire
    drawCircle(
        brush = Brush.radialGradient(
            listOf(Color.White.copy(alpha = 0.42f), Color.Transparent),
            center = Offset(ball.x - 14f, ball.y - 16f),
            radius = 14f,
        ),
        radius = 14f,
        center = Offset(ball.x - 14f, ball.y - 16f),
    )
    drawCircle(Color.White.copy(alpha = 0.55f), 3.6f, Offset(ball.x - 19f, ball.y - 21f))
}

private fun octagonPath(center: Offset, apothem: Float): Path {
    val circumradius = apothem / cos(PI / 8.0).toFloat()
    return Path().apply {
        for (k in 0 until 8) {
            val angle = PI / 8.0 + k * (PI / 4.0)
            val x = center.x + circumradius * cos(angle).toFloat()
            val y = center.y + circumradius * sin(angle).toFloat()
            if (k == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Boutons
// ─────────────────────────────────────────────────────────────────────────────

private fun DrawScope.drawArcadeButton(
    spec: ArcadeLayout.ArcadeButtonSpec,
    pressed: Boolean,
    textMeasurer: TextMeasurer,
    density: Density,
) {
    val c = spec.center
    val r = ArcadeLayout.ButtonRadius
    val accent = spec.color

    if (pressed) {
        drawGlowCircle(c, r * 0.80f, accent, coreWidth = 3.2f, intensity = 1.5f, brightCore = true)
    }
    // Coque extérieure du bouton
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(Color(0xFF333B46), Color(0xFF1C2229), Color(0xFF101419)),
            center = Offset(c.x, c.y - r * 0.35f),
            radius = r * 1.3f,
        ),
        radius = r,
        center = c,
    )
    drawCircle(Color(0xFF4A5562), r - 0.8f, c, style = Stroke(1.6f))
    // Creux sombre autour de l'anneau
    drawCircle(Color(0xFF0B0E12), r * 0.84f, c)
    drawCircle(Color(0xFF242C35), r * 0.84f, c, style = Stroke(1.6f))

    // Anneau néon
    drawGlowCircle(
        c,
        r * 0.76f,
        accent,
        coreWidth = if (pressed) 3.6f else 2.8f,
        intensity = if (pressed) 1.65f else 1.0f,
        brightCore = true,
    )

    // Face du bouton : s'enfonce légèrement quand on appuie
    val face = if (pressed) Offset(c.x, c.y + 2.2f) else c
    val faceRadius = if (pressed) r * 0.64f else r * 0.68f
    drawCircle(
        brush = Brush.radialGradient(
            colors = if (pressed) {
                listOf(lerpColor(Color(0xFF171C22), accent, 0.36f), Color(0xFF0C0F13))
            } else {
                listOf(Color(0xFF1F2630), Color(0xFF0D1115))
            },
            center = Offset(face.x, face.y - faceRadius * 0.35f),
            radius = faceRadius * 1.6f,
        ),
        radius = faceRadius,
        center = face,
    )
    drawCircle(
        color = if (pressed) accent.copy(alpha = 0.6f) else Color(0xFF2C3540),
        radius = faceRadius,
        center = face,
        style = Stroke(1.4f),
    )

    // Libellé + petite LED sous le libellé
    drawDesignText(
        textMeasurer,
        density,
        spec.label,
        Offset(face.x, face.y - 1.5f),
        sizeUnits = if (spec.label.length == 1) 22f else 19.5f,
        color = if (pressed) Color.White else spec.labelColor,
        weight = FontWeight.Bold,
        letterSpacingUnits = 0.8f,
    )
    drawCircle(
        color = if (pressed) Color.White else spec.labelColor.copy(alpha = 0.85f),
        radius = 2.4f,
        center = Offset(face.x, face.y + 22f),
    )
}
