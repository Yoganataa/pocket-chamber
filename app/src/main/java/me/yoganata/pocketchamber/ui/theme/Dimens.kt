package me.yoganata.pocketchamber.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

object Dimens {
  val MinTouch = 48.dp
  val ButtonHeight = 56.dp
  val ButtonRadius = 18.dp
  val SecondaryRadius = 16.dp
  val FieldRadius = 16.dp
  val CardRadius = 28.dp
  val HeroRadius = 36.dp
  val SheetTopRadius = 32.dp
  val ChipRadius = 12.dp
}

object AppShapes {
  val Button = RoundedCornerShape(Dimens.ButtonRadius)
  val Secondary = RoundedCornerShape(Dimens.SecondaryRadius)
  val Field = RoundedCornerShape(Dimens.FieldRadius)
  val Card = RoundedCornerShape(Dimens.CardRadius)
  val Hero = RoundedCornerShape(Dimens.HeroRadius)
  val Sheet = RoundedCornerShape(topStart = Dimens.SheetTopRadius, topEnd = Dimens.SheetTopRadius)
  val Chip = RoundedCornerShape(Dimens.ChipRadius)
  val Logo = RoundedCornerShape(
    topStart = 30.dp,
    topEnd = 30.dp,
    bottomEnd = 30.dp,
    bottomStart = 10.dp,
  )
}
