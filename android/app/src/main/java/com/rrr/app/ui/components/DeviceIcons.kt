package com.rrr.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.rrr.app.compatibility.Device

/** Pictogramme dessiné pour chaque périphérique. */
@Composable
fun DeviceIcon(device: Device, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(38.dp)) {
        val stroke = 1.8.dp.toPx()
        when (device) {
            Device.KEYBOARD -> {
                val h = size.height * 0.62f
                val top = (size.height - h) / 2f
                drawRoundRect(
                    color = color,
                    topLeft = Offset(0f, top),
                    size = Size(size.width, h),
                    cornerRadius = CornerRadius(5.dp.toPx()),
                    style = Stroke(width = stroke),
                )
                for (row in 0 until 2) {
                    val y = top + h * (0.32f + row * 0.24f)
                    for (i in 0 until 5) {
                        val x = size.width * (0.18f + i * 0.16f)
                        drawCircle(color = color, radius = 1.2.dp.toPx(), center = Offset(x, y))
                    }
                }
                drawLine(
                    color = color,
                    start = Offset(size.width * 0.34f, top + h * 0.78f),
                    end = Offset(size.width * 0.66f, top + h * 0.78f),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
            }

            Device.MOUSE -> {
                val w = size.width * 0.62f
                val left = (size.width - w) / 2f
                drawRoundRect(
                    color = color,
                    topLeft = Offset(left, 0f),
                    size = Size(w, size.height),
                    cornerRadius = CornerRadius(w / 2f),
                    style = Stroke(width = stroke),
                )
                drawLine(
                    color = color,
                    start = Offset(size.width / 2f, 0f),
                    end = Offset(size.width / 2f, size.height * 0.42f),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
                drawCircle(color = color, radius = 2.dp.toPx(), center = Offset(size.width / 2f, size.height * 0.26f))
            }

            Device.ARCADE -> {
                // Stick arcade : embase, levier à boule et quatre boutons
                val cx = size.width * 0.36f
                val baseY = size.height * 0.78f
                drawCircle(
                    color = color,
                    radius = size.width * 0.20f,
                    center = Offset(cx, baseY),
                    style = Stroke(width = stroke),
                )
                drawCircle(color = color, radius = size.width * 0.05f, center = Offset(cx, baseY))
                drawLine(
                    color = color,
                    start = Offset(cx, baseY),
                    end = Offset(cx, size.height * 0.40f),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
                drawCircle(color = color, radius = size.width * 0.14f, center = Offset(cx, size.height * 0.30f))
                val bx = size.width * 0.76f
                val by = size.height * 0.58f
                val gap = size.width * 0.16f
                val r = 2.1.dp.toPx()
                drawCircle(color = color, radius = r, center = Offset(bx - gap, by - gap))
                drawCircle(color = color, radius = r, center = Offset(bx + gap, by - gap))
                drawCircle(color = color, radius = r, center = Offset(bx - gap, by + gap))
                drawCircle(color = color, radius = r, center = Offset(bx + gap, by + gap))
            }

            else -> {
                val top = size.height * 0.22f
                val bodyH = size.height * 0.56f
                drawRoundRect(
                    color = color,
                    topLeft = Offset(0f, top),
                    size = Size(size.width, bodyH),
                    cornerRadius = CornerRadius(bodyH * 0.5f),
                    style = Stroke(width = stroke),
                )
                // Croix directionnelle
                val cx = size.width * 0.3f
                val cy = top + bodyH * 0.6f
                val arm = 4.dp.toPx()
                drawLine(color = color, start = Offset(cx - arm, cy), end = Offset(cx + arm, cy), strokeWidth = stroke, cap = StrokeCap.Round)
                drawLine(color = color, start = Offset(cx, cy - arm), end = Offset(cx, cy + arm), strokeWidth = stroke, cap = StrokeCap.Round)
                // Boutons
                val bx = size.width * 0.7f
                val by = top + bodyH * 0.44f
                drawCircle(color = color, radius = 1.8.dp.toPx(), center = Offset(bx, by))
                drawCircle(color = color, radius = 1.8.dp.toPx(), center = Offset(bx - 4.dp.toPx(), by + 4.dp.toPx()))
                drawCircle(color = color, radius = 1.8.dp.toPx(), center = Offset(bx + 4.dp.toPx(), by + 4.dp.toPx()))
            }
        }
    }
}
