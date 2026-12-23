package me.yoganata.pocketchamber.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
fun BackGlyph(color: Color, modifier: Modifier = Modifier, size: Dp = 20.dp) {
  Canvas(modifier.size(size)) {
    val stroke = Stroke(width = 2.2.dp.toPx() * (size.value / 20f), cap = StrokeCap.Round, join = StrokeJoin.Round)
    val path = Path().apply {
      moveTo(this@Canvas.size.width * 0.62f, this@Canvas.size.height * 0.18f)
      lineTo(this@Canvas.size.width * 0.28f, this@Canvas.size.height * 0.5f)
      lineTo(this@Canvas.size.width * 0.62f, this@Canvas.size.height * 0.82f)
    }
    drawPath(path, color, style = stroke)
  }
}

@Composable
fun CloseGlyph(color: Color, modifier: Modifier = Modifier, size: Dp = 18.dp) {
  Canvas(modifier.size(size)) {
    val inset = this.size.width * 0.22f
    val width = 2.dp.toPx() * (size.value / 18f)
    drawLine(color, Offset(inset, inset), Offset(this.size.width - inset, this.size.height - inset), width, StrokeCap.Round)
    drawLine(color, Offset(this.size.width - inset, inset), Offset(inset, this.size.height - inset), width, StrokeCap.Round)
  }
}

@Composable
fun CopyGlyph(color: Color, modifier: Modifier = Modifier, size: Dp = 18.dp) {
  Canvas(modifier.size(size)) {
    val strokeWidth = 1.7.dp.toPx() * (size.value / 18f)
    val stroke = Stroke(width = strokeWidth, join = StrokeJoin.Round)
    val backLeft = this.size.width * 0.3f
    val backTop = this.size.height * 0.12f
    val frontLeft = this.size.width * 0.14f
    val frontTop = this.size.height * 0.3f
    val frontSize = Size(this.size.width * 0.54f, this.size.height * 0.56f)
    drawRoundRect(
      color = color,
      topLeft = Offset(backLeft, backTop),
      size = Size(frontSize.width, frontSize.height),
      cornerRadius = CornerRadius(2.5.dp.toPx(), 2.5.dp.toPx()),
      style = stroke,
    )
    drawRoundRect(
      color = color,
      topLeft = Offset(frontLeft, frontTop),
      size = frontSize,
      cornerRadius = CornerRadius(2.5.dp.toPx(), 2.5.dp.toPx()),
      style = stroke,
    )
  }
}

@Composable
fun CheckGlyph(color: Color, modifier: Modifier = Modifier, size: Dp = 16.dp, strokeWidth: Dp = 2.2.dp) {
  Canvas(modifier.size(size)) {
    val path = Path().apply {
      moveTo(this@Canvas.size.width * 0.2f, this@Canvas.size.height * 0.52f)
      lineTo(this@Canvas.size.width * 0.42f, this@Canvas.size.height * 0.74f)
      lineTo(this@Canvas.size.width * 0.82f, this@Canvas.size.height * 0.28f)
    }
    drawPath(
      path,
      color,
      style = Stroke(width = strokeWidth.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
  }
}

@Composable
fun FailGlyph(color: Color, modifier: Modifier = Modifier, size: Dp = 14.dp) {
  Canvas(modifier.size(size)) {
    val inset = this.size.width * 0.24f
    val width = 2.dp.toPx()
    drawLine(color, Offset(inset, inset), Offset(this.size.width - inset, this.size.height - inset), width, StrokeCap.Round)
    drawLine(color, Offset(this.size.width - inset, inset), Offset(inset, this.size.height - inset), width, StrokeCap.Round)
  }
}

@Composable
fun ExpandGlyph(expanded: Boolean, color: Color, modifier: Modifier = Modifier, size: Dp = 16.dp) {
  Canvas(modifier.size(size)) {
    val path = Path().apply {
      if (expanded) {
        moveTo(this@Canvas.size.width * 0.2f, this@Canvas.size.height * 0.64f)
        lineTo(this@Canvas.size.width * 0.5f, this@Canvas.size.height * 0.34f)
        lineTo(this@Canvas.size.width * 0.8f, this@Canvas.size.height * 0.64f)
      } else {
        moveTo(this@Canvas.size.width * 0.2f, this@Canvas.size.height * 0.36f)
        lineTo(this@Canvas.size.width * 0.5f, this@Canvas.size.height * 0.66f)
        lineTo(this@Canvas.size.width * 0.8f, this@Canvas.size.height * 0.36f)
      }
    }
    drawPath(
      path,
      color,
      style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
  }
}
