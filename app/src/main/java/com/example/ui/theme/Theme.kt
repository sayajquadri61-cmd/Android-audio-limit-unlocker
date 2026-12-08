package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val DarkColorScheme = darkColorScheme(
    primary = CyanSignal,
    onPrimary = ObsidianBg,
    primaryContainer = CyanSignalDim,
    onPrimaryContainer = CyanSignal,
    secondary = AmberPeak,
    onSecondary = ObsidianBg,
    secondaryContainer = AmberPeakDim,
    onSecondaryContainer = AmberPeak,
    tertiary = CoralClip,
    onTertiary = ObsidianBg,
    tertiaryContainer = CoralClipDim,
    onTertiaryContainer = CoralClip,
    background = ObsidianBg,
    onBackground = TextPrimary,
    surface = SlateSurface,
    onSurface = TextPrimary,
    surfaceVariant = SlateSurfaceVariant,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLow = SlateSurface,
    surfaceContainer = SlateSurfaceVariant,
    surfaceContainerHigh = SlateElevated,
    outline = SlateOutline,
    outlineVariant = SlateOutline,
    error = CoralClip,
    onError = ObsidianBg,
)

private val LightColorScheme = lightColorScheme(
    primary = CyanSignalDark,
    onPrimary = AluminumSurface,
    primaryContainer = Color(0xFFC5F7EC),
    onPrimaryContainer = Color(0xFF002019),
    secondary = AmberPeakDark,
    onSecondary = AluminumSurface,
    secondaryContainer = Color(0xFFFFE5B8),
    onSecondaryContainer = Color(0xFF2B1700),
    tertiary = CoralClipDark,
    onTertiary = AluminumSurface,
    background = AluminumBg,
    onBackground = TextDarkPrimary,
    surface = AluminumSurface,
    onSurface = TextDarkPrimary,
    surfaceVariant = AluminumSurfaceVariant,
    onSurfaceVariant = TextDarkSecondary,
    outline = Color(0xFFCBD5E1),
    error = CoralClipDark,
    onError = AluminumSurface,
)

private val DirectAmpShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun DirectAmpTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = DirectAmpTypography,
        shapes = DirectAmpShapes,
        content = content,
    )
}
