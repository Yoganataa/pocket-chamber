package me.yoganata.pocketchamber.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

private val OpenChamberLightColorScheme =
  lightColorScheme(
    primary = PrimaryBlue,
    onPrimary = SurfaceLight,
    primaryContainer = PrimaryContainerBlue,
    onPrimaryContainer = TextPrimary,
    secondary = AccentYellow,
    onSecondary = OnAccentYellow,
    secondaryContainer = AccentYellow,
    onSecondaryContainer = OnAccentYellow,
    background = BackgroundLight,
    onBackground = TextPrimary,
    surface = SurfaceLight,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceVariantLight,
    onSurfaceVariant = TextMuted,
    error = ErrorRust,
    onError = SurfaceLight,
    errorContainer = ErrorContainerLight,
    onErrorContainer = ErrorRust,
    outline = OutlineSoft,
    outlineVariant = OutlineSoft,
  )

@Composable
fun OpenChamberTheme(content: @Composable () -> Unit) {
  MaterialTheme(
    colorScheme = OpenChamberLightColorScheme,
    typography = Typography,
    content = content,
  )
}
