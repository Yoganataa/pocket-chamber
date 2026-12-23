package me.yoganata.pocketchamber.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

// Resolved tokens from OpenChamber's bundled themes
// (packages/ui/src/lib/theme/themes/openchamber-light.json and openchamber-dark.json).
@Immutable
data class OpenChamberColors(
  val primary: Color,
  val primaryHover: Color,
  val primaryActive: Color,
  val primaryForeground: Color,
  val background: Color,
  val foreground: Color,
  val muted: Color,
  val mutedForeground: Color,
  val elevated: Color,
  val subtle: Color,
  val border: Color,
  val borderHover: Color,
  val hover: Color,
  val active: Color,
  val focusRing: Color,
  val error: Color,
  val errorForeground: Color,
  val warning: Color,
  val success: Color,
  val successForeground: Color,
  val info: Color,
  val syntaxBackground: Color,
  val syntaxForeground: Color,
) {
  val primaryContainer: Color get() = primary.copy(alpha = 0.125f)
  val errorContainer: Color get() = error.copy(alpha = 0.125f)
  val successContainer: Color get() = success.copy(alpha = 0.125f)
}

internal val LightColors =
  OpenChamberColors(
    primary = Color(0xFFB35017),
    primaryHover = Color(0xFF9A4310),
    primaryActive = Color(0xFF85390C),
    primaryForeground = Color(0xFFFFFFFF),
    background = Color(0xFFFDFCFA),
    foreground = Color(0xFF262521),
    muted = Color(0xFFF7F6F4),
    mutedForeground = Color(0xFF696960),
    elevated = Color(0xFFF3F2F0),
    subtle = Color(0xFFF7F6F4),
    border = Color(0xBFE5E1DE),
    borderHover = Color(0xFFCBC7C2),
    hover = Color(0x0A000000),
    active = Color(0x14000000),
    focusRing = Color(0x55B35017),
    error = Color(0xFFB7493F),
    errorForeground = Color(0xFFFFFFFF),
    warning = Color(0xFF886914),
    success = Color(0xFF517734),
    successForeground = Color(0xFFFFFFFF),
    info = Color(0xFF2C6EBD),
    syntaxBackground = Color(0xFFFAF9F7),
    syntaxForeground = Color(0xFF262521),
  )

internal val DarkColors =
  OpenChamberColors(
    primary = Color(0xFFDA7C47),
    primaryHover = Color(0xFFEB8C57),
    primaryActive = Color(0xFFFD9B66),
    primaryForeground = Color(0xFF000000),
    background = Color(0xFF120F0E),
    foreground = Color(0xFFEBE7DC),
    muted = Color(0xFF0E0C0B),
    mutedForeground = Color(0xFF9A978D),
    elevated = Color(0xFF1B1918),
    subtle = Color(0xFF171616),
    border = Color(0xBF242323),
    borderHover = Color(0xFF504E4C),
    hover = Color(0x0FFFFFFF),
    active = Color(0x1AFFFFFF),
    focusRing = Color(0x55DA7C47),
    error = Color(0xFFDA5B4A),
    errorForeground = Color(0xFF000000),
    warning = Color(0xFFC67F13),
    success = Color(0xFF76AD4F),
    successForeground = Color(0xFF000000),
    info = Color(0xFF479FE6),
    syntaxBackground = Color(0xFF100E0D),
    syntaxForeground = Color(0xFFEBE7DC),
  )
