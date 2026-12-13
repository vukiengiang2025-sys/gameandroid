package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val ParticleLabDarkColorScheme = darkColorScheme(
    primary = CyanPulse,
    onPrimary = OnCyanPulse,
    primaryContainer = TelemetrySurfaceVariant,
    onPrimaryContainer = CyanPulse,
    secondary = IndigoOrbit,
    onSecondary = OnIndigoOrbit,
    tertiary = TealAccent,
    background = VoidNavy,
    onBackground = InkPrimary,
    surface = TelemetrySurface,
    onSurface = InkPrimary,
    surfaceVariant = TelemetrySurfaceVariant,
    onSurfaceVariant = InkSecondary,
    outline = TelemetryOutline,
    error = AmberSlowdown
)

@Composable
fun MyApplicationTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = ParticleLabDarkColorScheme,
        typography = Typography,
        content = content
    )
}
