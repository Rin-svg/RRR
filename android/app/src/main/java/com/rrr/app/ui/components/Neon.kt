package com.rrr.app.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rrr.app.ui.theme.RrrBackground
import com.rrr.app.ui.theme.RrrBorder
import com.rrr.app.ui.theme.RrrCyan
import com.rrr.app.ui.theme.RrrPanelBorder
import com.rrr.app.ui.theme.RrrPurple
import com.rrr.app.ui.theme.RrrSurface
import com.rrr.app.ui.theme.RrrSurfaceLight
import com.rrr.app.ui.theme.RrrText

/** Fond sombre avec deux halos discrets, comme sur les maquettes. */
@Composable
fun NeonBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF0A1118), RrrBackground)))
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(
                Brush.radialGradient(
                    colors = listOf(RrrCyan.copy(alpha = 0.08f), Color.Transparent),
                    center = Offset(size.width * 0.12f, size.height * 0.25f),
                    radius = size.maxDimension * 0.55f,
                )
            )
            drawRect(
                Brush.radialGradient(
                    colors = listOf(RrrPurple.copy(alpha = 0.07f), Color.Transparent),
                    center = Offset(size.width * 0.9f, size.height * 0.85f),
                    radius = size.maxDimension * 0.6f,
                )
            )
        }
        content()
    }
}

/** Cadre arrondi qui contient l'interface de contrôle. */
@Composable
fun ScreenFrame(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .background(RrrSurface)
            .border(1.dp, RrrPanelBorder, RoundedCornerShape(22.dp)),
        content = content,
    )
}

/**
 * Touche néon : s'enfonce au toucher, s'illumine, et affiche un petit reflet en haut
 * quand elle est active. Chaque touche a son propre `pointerInput` : plusieurs doigts
 * peuvent appuyer en même temps sans se mélanger.
 */
@Composable
fun NeonKey(
    label: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    accent: Color = RrrCyan,
    shape: Shape = RoundedCornerShape(8.dp),
    enabled: Boolean = true,
    fontSize: TextUnit = 12.sp,
    activeAlpha: Float = 0.24f,
    haptic: Boolean = true,
    onPress: () -> Unit = {},
    onRelease: () -> Unit = {},
    custom: (@Composable BoxScope.() -> Unit)? = null,
) {
    val press = rememberUpdatedState(onPress)
    val release = rememberUpdatedState(onRelease)
    val haptics = LocalHapticFeedback.current
    val glow by animateFloatAsState(
        targetValue = if (active && enabled) 1f else 0f,
        animationSpec = tween(durationMillis = 80),
        label = "keyGlow",
    )
    val scale by animateFloatAsState(
        targetValue = if (active && enabled) 0.93f else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessHigh),
        label = "keyScale",
    )
    val glowModifier = if (glow > 0.01f) {
        Modifier.shadow(16.dp * glow, shape, clip = false, ambientColor = accent, spotColor = accent)
    } else {
        Modifier
    }
    val background = lerp(RrrSurfaceLight, accent, glow * 0.34f)
    val borderColor = lerp(RrrBorder, accent, glow)

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .then(glowModifier)
            .clip(shape)
            .background(background)
            .border(1.dp, borderColor, shape)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(
                    onPress = {
                        press.value()
                        if (haptic) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        try {
                            tryAwaitRelease()
                        } finally {
                            release.value()
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        if (custom != null) {
            custom()
        } else {
            Text(
                text = label,
                color = lerp(RrrText, Color.White, glow),
                fontSize = fontSize,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                maxLines = 1,
                softWrap = false,
            )
        }
        // Reflet en haut de la touche : confirme la frappe sans cacher le libellé.
        if (glow > 0.01f) {
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth(0.55f)
                    .height(2.dp)
                    .graphicsLayer { alpha = glow }
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color.Transparent, Color.White.copy(alpha = 0.9f), Color.Transparent)
                        ),
                        RoundedCornerShape(50),
                    )
            )
        }
    }
}

@Composable
fun GlowDot(color: Color, size: Dp = 8.dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size * 2)) {
        val r = size.toPx() / 2f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(color.copy(alpha = 0.55f), Color.Transparent),
                center = center,
                radius = r * 2f,
            ),
            radius = r * 2f,
            center = center,
        )
        drawCircle(color = color, radius = r, center = center)
    }
}

@Composable
fun PowerIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(18.dp)) {
        val stroke = 2.dp.toPx()
        val pad = size.minDimension * 0.18f
        drawArc(
            color = color,
            startAngle = -55f,
            sweepAngle = 290f,
            useCenter = false,
            topLeft = Offset(pad, pad * 1.15f),
            size = Size(size.width - pad * 2, size.height - pad * 2),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        drawLine(
            color = color,
            start = Offset(size.width / 2f, size.height * 0.04f),
            end = Offset(size.width / 2f, size.height * 0.48f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

@Composable
fun GearIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(17.dp)) {
        val stroke = 1.5.dp.toPx()
        val r = size.minDimension * 0.26f
        drawCircle(color = color, radius = r, center = center, style = Stroke(width = stroke))
        drawCircle(color = color, radius = r * 0.32f, center = center)
        for (i in 0 until 8) {
            val angle = Math.toRadians((i * 45).toDouble())
            val dx = kotlin.math.cos(angle).toFloat()
            val dy = kotlin.math.sin(angle).toFloat()
            drawLine(
                color = color,
                start = Offset(center.x + dx * r * 1.2f, center.y + dy * r * 1.2f),
                end = Offset(center.x + dx * r * 1.7f, center.y + dy * r * 1.7f),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }
    }
}

@Composable
fun BatteryIcon(color: Color, modifier: Modifier = Modifier, level: Float = 0.8f) {
    Canvas(modifier.size(width = 20.dp, height = 11.dp)) {
        val stroke = 1.2.dp.toPx()
        val bodyW = size.width * 0.86f
        val bodyH = size.height
        drawRoundRect(
            color = color.copy(alpha = 0.8f),
            size = Size(bodyW, bodyH),
            cornerRadius = CornerRadius(2.dp.toPx()),
            style = Stroke(width = stroke),
        )
        drawRoundRect(
            color = color,
            topLeft = Offset(stroke * 1.6f, stroke * 1.6f),
            size = Size((bodyW - stroke * 3.2f) * level.coerceIn(0f, 1f), bodyH - stroke * 3.2f),
            cornerRadius = CornerRadius(1.dp.toPx()),
        )
        drawRoundRect(
            color = color.copy(alpha = 0.8f),
            topLeft = Offset(bodyW + 1.dp.toPx(), bodyH * 0.28f),
            size = Size(size.width * 0.1f, bodyH * 0.44f),
            cornerRadius = CornerRadius(1.dp.toPx()),
        )
    }
}

/** Petite icône clavier dessinée (pour la touche de repli du clavier). */
@Composable
fun KeyboardGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(18.dp)) {
        val stroke = 1.3.dp.toPx()
        drawRoundRect(
            color = color,
            size = size,
            cornerRadius = CornerRadius(3.dp.toPx()),
            style = Stroke(width = stroke),
        )
        val rows = 3
        for (row in 0 until rows) {
            val y = size.height * (0.26f + row * 0.2f)
            val count = if (row == rows - 1) 4 else 5
            val startX = size.width * (if (row == rows - 1) 0.26f else 0.2f)
            val endX = size.width * (if (row == rows - 1) 0.74f else 0.8f)
            for (i in 0 until count) {
                val x = startX + (endX - startX) * i / (count - 1)
                drawCircle(color = color, radius = 0.9.dp.toPx(), center = Offset(x, y))
            }
        }
    }
}

/** Libellé de section discret. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(),
        color = RrrText.copy(alpha = 0.55f),
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.2.sp,
        modifier = modifier,
    )
}
