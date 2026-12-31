package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val DarkroomColorScheme = darkColorScheme(
    primary = AmberPrimary,
    onPrimary = ObsidianBlack,
    primaryContainer = AmberContainer,
    onPrimaryContainer = AmberOnContainer,
    secondary = FilmTeal,
    onSecondary = ObsidianBlack,
    secondaryContainer = ZincSurfaceHigh,
    onSecondaryContainer = TextPrimary,
    tertiary = AmberBright,
    onTertiary = ObsidianBlack,
    background = DarkroomCanvas,
    onBackground = TextPrimary,
    surface = ZincSurface,
    onSurface = TextPrimary,
    surfaceVariant = ZincSurfaceElevated,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = ObsidianBlack,
    surfaceContainerLow = ZincSurface,
    surfaceContainer = ZincSurfaceElevated,
    surfaceContainerHigh = ZincSurfaceHigh,
    surfaceContainerHighest = ZincBorder,
    outline = ZincBorderBright,
    outlineVariant = ZincBorder,
    error = SignalRed,
    onError = TextPrimary,
)

private val DarkroomShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun FilmSimPocketTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = DarkroomColorScheme,
        typography = FilmSimTypography,
        shapes = DarkroomShapes,
        content = content,
    )
}
