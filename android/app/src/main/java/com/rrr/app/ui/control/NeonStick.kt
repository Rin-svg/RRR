package com.rrr.app.ui.control

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.rrr.app.ui.theme.RrrSurfaceLight
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Joystick néon :
 * - le bouton suit le doigt au pixel près ;
 * - un arc de lumière s'allume seulement dans la direction du geste ;
 * - un déclic tactile se déclenche quand le stick atteint le bord ;
 * - au relâchement, le stick revient au centre d'un ressort vif et amorti.
 * Chaque stick a son propre `pointerInput` : les deux sticks et les boutons marchent ensemble.
 */
@Composable
fun NeonStick(
    accent: Color,
    size: Dp,
    modifier: Modifier = Modifier,
    comfortSettings: ComfortSettings = ComfortSettings(),
    onChange: (x: Float, y: Float, pressed: Boolean) -> Unit,
    onTap: () -> Unit = {},
) {
    val change = rememberUpdatedState(onChange)
    val tap = rememberUpdatedState(onTap)
    val currentComfort = rememberUpdatedState(comfortSettings)
    val haptics = LocalHapticFeedback.current
    val knob = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    var drag by remember { mutableStateOf(Offset.Zero) }
    var active by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .size(size)
            .pointerInput(Unit) {
                val slop = viewConfiguration.touchSlop
                val viewSize = this.size
                val center = Offset(viewSize.width / 2f, viewSize.height / 2f)
                while (true) {
                    var tapOnly = false
                    awaitPointerEventScope {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        active = true
                        var edgeLatched = false
                        var travel = 0f
                        var last = down.position

                        fun update(position: Offset) {
                            val comfort = currentComfort.value
                            val maxRadius = (minOf(viewSize.width, viewSize.height) * 0.34f * comfort.stickTravelScale)
                                .coerceAtLeast(1f)
                            val delta = position - center
                            val distance = delta.getDistance()
                            val clamped = if (distance > maxRadius) delta / distance * maxRadius else delta
                            drag = clamped
                            val rawX = clamped.x / maxRadius
                            val rawY = clamped.y / maxRadius
                            val rawMag = sqrt(rawX * rawX + rawY * rawY).coerceIn(0f, 1f)
                            val curvedMag = applyStickResponseCurve(rawMag, comfort.deadzone, comfort.curveExponent)
                            val scale = if (rawMag > 0f) curvedMag / rawMag else 0f
                            val nx = (rawX * scale).coerceIn(-1f, 1f)
                            val ny = (rawY * scale).coerceIn(-1f, 1f)
                            if (rawMag >= 0.96f) {
                                if (!edgeLatched) {
                                    edgeLatched = true
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                }
                            } else if (rawMag < 0.86f) {
                                edgeLatched = false
                            }
                            change.value(nx, ny, true)
                        }

                        update(down.position)
                        while (true) {
                            val event = awaitPointerEvent()
                            val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!pointer.pressed) break
                            travel += (pointer.position - last).getDistance()
                            last = pointer.position
                            update(pointer.position)
                            pointer.consume()
                        }
                        tapOnly = travel < slop
                    }
                    // Hors de la portée restreinte : on peut animer le retour au centre.
                    knob.snapTo(drag)
                    drag = Offset.Zero
                    active = false
                    if (tapOnly) {
                        tap.value()
                    } else {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    change.value(0f, 0f, false)
                    knob.animateTo(
                        targetValue = Offset.Zero,
                        animationSpec = spring(dampingRatio = 0.78f, stiffness = 3000f),
                    )
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val center = this.center
            val r = this.size.minDimension / 2f
            val knobValue = if (active) drag else knob.value
            val magnitude = hypot(knobValue.x, knobValue.y)
            val knobRadius = r * 0.36f
            val normalized = (knobValue / (r * 0.34f)).getDistance().coerceIn(0f, 1f)

            // Halo ambiant
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(accent.copy(alpha = if (active) 0.26f else 0.12f), Color.Transparent),
                    center = center,
                    radius = r,
                ),
                radius = r,
                center = center,
            )

            // Anneau extérieur
            val ringRadius = r * 0.84f
            drawCircle(
                color = accent.copy(alpha = if (active) 0.55f else 0.32f),
                radius = ringRadius,
                center = center,
                style = Stroke(width = 1.5.dp.toPx()),
            )

            // Arc de lumière directionnel
            if (magnitude > 1f) {
                val angle = Math.toDegrees(atan2(knobValue.y, knobValue.x).toDouble()).toFloat()
                val sweep = 18f + 110f * normalized
                val arcTopLeft = Offset(center.x - ringRadius, center.y - ringRadius)
                val arcSize = Size(ringRadius * 2f, ringRadius * 2f)
                drawArc(
                    color = accent.copy(alpha = 0.30f),
                    startAngle = angle - sweep / 2f,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = Stroke(width = 9.dp.toPx(), cap = StrokeCap.Round),
                )
                drawArc(
                    color = accent,
                    startAngle = angle - sweep / 2f,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round),
                )
            }

            // Bouton du stick
            val knobCenter = center + knobValue
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(accent.copy(alpha = if (active) 0.45f else 0.28f), Color.Transparent),
                    center = knobCenter,
                    radius = knobRadius * 1.8f,
                ),
                radius = knobRadius * 1.8f,
                center = knobCenter,
            )
            drawCircle(
                color = RrrSurfaceLight.copy(alpha = 0.96f),
                radius = knobRadius,
                center = knobCenter,
            )
            drawCircle(
                color = accent.copy(alpha = if (active) 0.95f else 0.7f),
                radius = knobRadius,
                center = knobCenter,
                style = Stroke(width = 2.dp.toPx()),
            )
            drawCircle(
                color = accent.copy(alpha = if (active) 0.35f else 0.2f),
                radius = knobRadius * 0.45f,
                center = knobCenter,
            )
            drawCircle(
                color = Color.White.copy(alpha = if (active) 0.9f else 0.5f),
                radius = knobRadius * 0.14f,
                center = knobCenter,
            )
        }
        // Légère mise à l'échelle quand le stick est actif.
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val s = if (active) 1.03f else 1f
                    scaleX = s
                    scaleY = s
                }
        )
    }
}
