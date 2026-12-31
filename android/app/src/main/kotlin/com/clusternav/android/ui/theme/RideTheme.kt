package com.clusternav.android.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

@Immutable
data class RideSemanticColors(
    val warning: Color,
    val success: Color,
    val danger: Color,
    val successContainer: Color
)

private val LightSemanticColors = RideSemanticColors(
    warning = Color(0xFF9A5800),
    success = Color(0xFF126B46),
    danger = Color(0xFFDC2626),
    successContainer = Color(0xFFD8F3E5)
)

private val DarkSemanticColors = RideSemanticColors(
    warning = Color(0xFFFBBF24),
    success = Color(0xFF34D399),
    danger = Color(0xFFF87171),
    successContainer = Color(0xFF0E3B2B)
)

val LocalRideSemanticColors = staticCompositionLocalOf { LightSemanticColors }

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
    secondary = Color(0xFF334155),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCE5F2),
    onSecondaryContainer = Color(0xFF0F172A),
    tertiary = Color(0xFF0E7490),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFCFFAFE),
    onTertiaryContainer = Color(0xFF083344),
    error = RidePalette.Danger,
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
    background = Color(0xFFF4F6FA),
    onBackground = Color(0xFF121620),
    surface = Color.White,
    onSurface = Color(0xFF121620),
    surfaceVariant = Color(0xFFE7ECF4),
    onSurfaceVariant = Color(0xFF475066),
    surfaceDim = Color(0xFFD9E0EC),
    surfaceBright = Color.White,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF1F4F9),
    surfaceContainer = Color(0xFFEBEEF5),
    surfaceContainerHigh = Color(0xFFE3E8F1),
    surfaceContainerHighest = Color(0xFFDCE2EC),
    outline = Color(0xFF75819A),
    outlineVariant = Color(0xFFCBD4E1),
    inverseSurface = Color(0xFF1E293B),
    inverseOnSurface = Color(0xFFF1F5F9),
    inversePrimary = RidePalette.CobaltLight
)

private val DarkColors = darkColorScheme(
    primary = RidePalette.CobaltLight,
    onPrimary = Color(0xFF091B47),
    primaryContainer = RidePalette.CobaltDark,
    onPrimaryContainer = Color(0xFFDCE6FF),
    secondary = RidePalette.CyanTurn,
    onSecondary = Color(0xFF002B33),
    secondaryContainer = Color(0xFF1E2F4A),
    onSecondaryContainer = Color(0xFFD8E6FF),
    tertiary = Color(0xFF67E8F9),
    onTertiary = Color(0xFF083344),
    tertiaryContainer = Color(0xFF155E75),
    onTertiaryContainer = Color(0xFFCFFAFE),
    error = Color(0xFFF87171),
    onError = Color(0xFF450A0A),
    errorContainer = Color(0xFF7F1D1D),
    onErrorContainer = Color(0xFFFEE2E2),
    background = Color(0xFF0D1117),
    onBackground = Color(0xFFF1F5F9),
    surface = Color(0xFF121720),
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF1E2530),
    onSurfaceVariant = Color(0xFFAEB7C7),
    surfaceDim = Color(0xFF0B0F15),
    surfaceBright = Color(0xFF283140),
    surfaceContainerLowest = Color(0xFF090C11),
    surfaceContainerLow = Color(0xFF131923),
    surfaceContainer = Color(0xFF171E2A),
    surfaceContainerHigh = Color(0xFF1E2634),
    surfaceContainerHighest = Color(0xFF252F40),
    outline = Color(0xFF64748B),
    outlineVariant = Color(0xFF334155),
    inverseSurface = Color(0xFFE2E8F0),
    inverseOnSurface = Color(0xFF0F172A),
    inversePrimary = RidePalette.Cobalt
)

@Composable
fun RideTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val semanticColors = if (darkTheme) DarkSemanticColors else LightSemanticColors
    CompositionLocalProvider(LocalRideSemanticColors provides semanticColors) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColors else LightColors,
            content = content
        )
    }
}
