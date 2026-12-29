package com.clusternav.android.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object RidePalette {
    val Cobalt = Color(0xFF2E5EC4)
    val CobaltDark = Color(0xFF17357F)
    val CobaltLight = Color(0xFF7EA2F5)
    val Success = Color(0xFF22A06B)
    val Warning = Color(0xFFF59E0B)
    val Danger = Color(0xFFDC2626)
    val CyanTurn = Color(0xFF22D3EE)
    val OverMap = Color(0xA3000000)
    val CockpitBg = Color(0xFF000000)
}

private val LightColors = lightColorScheme(
    primary = RidePalette.Cobalt,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE6FF),
    onPrimaryContainer = Color(0xFF0A2055),
    secondary = RidePalette.CobaltDark,
    onSecondary = Color.White,
    error = RidePalette.Danger,
    onError = Color.White,
    background = Color(0xFFF6F7FB),
    onBackground = Color(0xFF121620),
    surface = Color.White,
    onSurface = Color(0xFF121620),
    surfaceVariant = Color(0xFFE9EDF5),
    onSurfaceVariant = Color(0xFF475066)
)

private val DarkColors = darkColorScheme(
    primary = RidePalette.CobaltLight,
    onPrimary = Color(0xFF091B47),
    primaryContainer = RidePalette.CobaltDark,
    onPrimaryContainer = Color(0xFFDCE6FF),
    secondary = RidePalette.CyanTurn,
    onSecondary = Color(0xFF002B33),
    error = Color(0xFFF87171),
    onError = Color(0xFF450A0A),
    background = Color(0xFF0D1117),
    onBackground = Color(0xFFF1F5F9),
    surface = Color(0xFF161B22),
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF21262D),
    onSurfaceVariant = Color(0xFFAEB7C7)
)

@Composable
fun RideTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content
    )
}
