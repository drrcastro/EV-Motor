package com.evmotor.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object EvColors {
    val Background = Color(0xFF0B0E14)
    val Surface = Color(0xFF141923)
    val SurfaceVariant = Color(0xFF1D2432)
    val Border = Color(0xFF2B3548)
    val PrimaryOrange = Color(0xFFFF5A1F)
    val SecondaryCyan = Color(0xFF00D4FF)
    val Redline = Color(0xFFFF2A44)
    val GreenOk = Color(0xFF22C55E)
    val AmberWarn = Color(0xFFF59E0B)
    val TextPrimary = Color(0xFFF3F6FC)
    val TextMuted = Color(0xFF94A3B8)
}

private val EvDarkColorScheme = darkColorScheme(
    primary = EvColors.PrimaryOrange,
    onPrimary = Color.White,
    secondary = EvColors.SecondaryCyan,
    onSecondary = Color(0xFF001F29),
    background = EvColors.Background,
    onBackground = EvColors.TextPrimary,
    surface = EvColors.Surface,
    onSurface = EvColors.TextPrimary,
    surfaceVariant = EvColors.SurfaceVariant,
    onSurfaceVariant = EvColors.TextMuted,
    error = EvColors.Redline,
    onError = Color.White
)

@Composable
fun EvMotorTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = EvDarkColorScheme,
        content = content
    )
}
