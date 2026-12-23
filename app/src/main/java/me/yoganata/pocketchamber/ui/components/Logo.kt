package me.yoganata.pocketchamber.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.yoganata.pocketchamber.R
import me.yoganata.pocketchamber.ui.theme.AppShapes
import me.yoganata.pocketchamber.ui.theme.OpenChamberPalette

/**
 * The supplied Pocket Chamber mark in a tile whose bottom-left corner is sharper than the
 * other three, a small repeated gesture that ties the native shell to the icon.
 */
@Composable
fun Logo(
  modifier: Modifier = Modifier,
  size: Dp = 96.dp,
  cornerRadius: Dp? = null,
  faded: Boolean = false,
  contentDescription: String? = null,
) {
  val colors = OpenChamberPalette.current
  val shape = if (cornerRadius != null) RoundedCornerShape(cornerRadius) else AppShapes.Logo
  Box(
    modifier = modifier
      .size(size)
      .alpha(if (faded) 0.32f else 1f)
      .clip(shape)
      .background(Color(0xFF0C0A09))
      .border(1.dp, colors.border, shape),
    contentAlignment = Alignment.Center,
  ) {
    Image(
      painter = painterResource(R.drawable.logo_pocket_chamber),
      contentDescription = contentDescription,
      modifier = Modifier.matchParentSize(),
      contentScale = ContentScale.Crop,
    )
  }
}
