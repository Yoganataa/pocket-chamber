package me.yoganata.pocketchamber.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf

private val LocalOpenChamberColors = staticCompositionLocalOf { LightColors }

object OpenChamberPalette {
  val current: OpenChamberColors
    @Composable
    @ReadOnlyComposable
    get() = LocalOpenChamberColors.current
}

private fun OpenChamberColors.toColorScheme(dark: Boolean): ColorScheme {
  val base = if (dark) darkColorScheme() else lightColorScheme()
  return base.copy(
    primary = primary,
    onPrimary = primaryForeground,
    primaryContainer = primaryContainer,
    onPrimaryContainer = foreground,
    inversePrimary = primaryHover,
    secondary = muted,
    onSecondary = foreground,
    secondaryContainer = subtle,
    onSecondaryContainer = foreground,
    tertiary = success,
    onTertiary = successForeground,
    tertiaryContainer = successContainer,
    onTertiaryContainer = foreground,
    background = background,
    onBackground = foreground,
    surface = elevated,
    onSurface = foreground,
    surfaceVariant = muted,
    onSurfaceVariant = mutedForeground,
    surfaceTint = primary,
    inverseSurface = foreground,
    inverseOnSurface = background,
    error = error,
    onError = errorForeground,
    errorContainer = errorContainer,
    onErrorContainer = foreground,
    outline = border,
    outlineVariant = border,
    surfaceBright = elevated,
    surfaceDim = muted,
    surfaceContainer = elevated,
    surfaceContainerHigh = elevated,
    surfaceContainerHighest = subtle,
    surfaceContainerLow = muted,
    surfaceContainerLowest = background,
  )
}

private val LightColorScheme = LightColors.toColorScheme(dark = false)
private val DarkColorScheme = DarkColors.toColorScheme(dark = true)

private val MaterialShapes = Shapes(
  extraSmall = AppShapes.Chip,
  small = AppShapes.Secondary,
  medium = AppShapes.Card,
  large = AppShapes.Hero,
  extraLarge = AppShapes.Sheet,
)

@Composable
fun OpenChamberTheme(
  darkTheme: Boolean = isSystemInDarkTheme(),
  content: @Composable () -> Unit,
) {
  val colors = if (darkTheme) DarkColors else LightColors
  CompositionLocalProvider(LocalOpenChamberColors provides colors) {
    MaterialTheme(
      colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme,
      typography = Typography,
      shapes = MaterialShapes,
      content = content,
    )
  }
}
