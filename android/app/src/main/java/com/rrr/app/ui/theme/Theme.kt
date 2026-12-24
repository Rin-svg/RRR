package com.rrr.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val RrrDarkColorScheme = darkColorScheme(
    primary = RrrCyan,
    onPrimary = Color(0xFF00141C),
    secondary = RrrPurple,
    onSecondary = Color(0xFF0B0620),
    tertiary = RrrBlue,
    background = RrrBackground,
    onBackground = RrrText,
    surface = RrrSurface,
    onSurface = RrrText,
    surfaceVariant = RrrSurfaceLight,
    onSurfaceVariant = RrrTextDim,
    error = RrrRed,
    onError = Color(0xFF2B060B),
    outline = RrrBorder,
)

@Composable
fun RRRTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = RrrDarkColorScheme,
        content = content,
    )
}
