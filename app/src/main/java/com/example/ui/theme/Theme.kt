package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val SonCamColorScheme = darkColorScheme(
    primary = CyanPulse,
    onPrimary = NavyVoid,
    primaryContainer = CyanContainer,
    onPrimaryContainer = CyanBright,
    secondary = EmeraldLive,
    onSecondary = NavyVoid,
    secondaryContainer = EmeraldContainer,
    onSecondaryContainer = EmeraldLive,
    tertiary = AmberPending,
    onTertiary = NavyVoid,
    tertiaryContainer = AmberContainer,
    onTertiaryContainer = AmberPending,
    background = NavyDeep,
    onBackground = IceText,
    surface = NavySurface,
    onSurface = IceText,
    surfaceVariant = NavySurfaceHigh,
    onSurfaceVariant = SlateMuted,
    surfaceContainerLowest = NavyVoid,
    surfaceContainerLow = NavyDeep,
    surfaceContainer = NavySurface,
    surfaceContainerHigh = NavySurfaceHigh,
    surfaceContainerHighest = NavySurfaceHighest,
    outline = NavyOutline,
    outlineVariant = NavyOutlineSubtle,
    error = CrimsonStop,
    onError = IceText,
    errorContainer = CrimsonContainer,
    onErrorContainer = CrimsonBright
)

val SonCamShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun SonCamTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SonCamColorScheme,
        typography = AppTypography,
        shapes = SonCamShapes,
        content = content
    )
}
