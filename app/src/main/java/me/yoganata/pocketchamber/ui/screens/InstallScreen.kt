package me.yoganata.pocketchamber.ui.screens

import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import me.yoganata.pocketchamber.R
import me.yoganata.pocketchamber.runtime.EngineState
import me.yoganata.pocketchamber.runtime.FileTrees
import me.yoganata.pocketchamber.runtime.LogLine
import me.yoganata.pocketchamber.ui.components.ConfirmDialog
import me.yoganata.pocketchamber.ui.components.DividerLine
import me.yoganata.pocketchamber.ui.components.ExpandGlyph
import me.yoganata.pocketchamber.ui.components.LogLinesView
import me.yoganata.pocketchamber.ui.components.QuietButton
import me.yoganata.pocketchamber.ui.components.SetupStepsCard
import me.yoganata.pocketchamber.ui.components.StatusChip
import me.yoganata.pocketchamber.ui.components.installStageLabel
import me.yoganata.pocketchamber.ui.components.setupStepsFor
import me.yoganata.pocketchamber.ui.theme.AppShapes
import me.yoganata.pocketchamber.ui.theme.JakartaSans
import me.yoganata.pocketchamber.ui.theme.JetBrainsMono
import me.yoganata.pocketchamber.ui.theme.OpenChamberPalette

@Composable
fun InstallScreen(
  state: EngineState.Installing,
  logs: List<LogLine>,
  onCancel: () -> Unit,
) {
  val colors = OpenChamberPalette.current
  var expanded by rememberSaveable { mutableStateOf(false) }
  var showCancelDialog by rememberSaveable { mutableStateOf(false) }
  val stageLabel = installStageLabel(state.stage)
  val subline = when {
    state.totalBytes > 0L ->
      "${FileTrees.formatMegabytes(state.doneBytes)} / ${FileTrees.formatMegabytes(state.totalBytes)}"
    state.doneBytes > 0L -> FileTrees.formatMegabytes(state.doneBytes)
    else -> stringResource(R.string.install_blob_working)
  }
  val detail = state.detail.trim().takeIf { it.isNotEmpty() && it != subline }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(colors.background)
      .systemBarsPadding()
      .verticalScroll(rememberScrollState())
      .padding(horizontal = 20.dp),
  ) {
    Spacer(Modifier.height(16.dp))
    StatusChip(
      label = stringResource(R.string.install_chip),
      dotColor = colors.primary,
    )
    Spacer(Modifier.height(14.dp))
    Text(
      text = stringResource(R.string.install_title),
      style = MaterialTheme.typography.headlineMedium,
      color = colors.foreground,
    )
    Spacer(Modifier.height(6.dp))
    Text(
      text = stringResource(R.string.install_subtitle),
      style = MaterialTheme.typography.bodyMedium,
      color = colors.mutedForeground,
    )
    Spacer(Modifier.height(18.dp))
    Box(
      modifier = Modifier.fillMaxWidth(),
      contentAlignment = Alignment.Center,
    ) {
      ProgressBlob(
        percent = state.percent,
        subline = subline,
        modifier = Modifier.size(176.dp),
      )
    }
    Spacer(Modifier.height(6.dp))
    WavyProgress(
      fraction = state.percent?.let { it / 100f },
      modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(8.dp))
    Column(
      modifier = Modifier.fillMaxWidth(),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      Text(
        text = stageLabel,
        style = MaterialTheme.typography.titleSmall,
        color = colors.foreground,
        textAlign = TextAlign.Center,
      )
      if (detail != null) {
        Text(
          text = detail,
          style = MaterialTheme.typography.bodySmall,
          color = colors.mutedForeground,
          textAlign = TextAlign.Center,
        )
      }
    }
    Spacer(Modifier.height(18.dp))
    SetupStepsCard(steps = setupStepsFor(state))
    Spacer(Modifier.height(14.dp))
    Surface(
      color = colors.syntaxBackground,
      shape = AppShapes.Card,
      border = BorderStroke(1.dp, colors.border),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column {
        val toggleLabel = stringResource(
          if (expanded) R.string.install_live_logs_hide else R.string.install_live_logs_show,
        )
        val expandedState = stringResource(
          if (expanded) R.string.install_live_logs_hide else R.string.install_live_logs_show,
        )
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(
              role = Role.Button,
              onClickLabel = toggleLabel,
              onClick = { expanded = !expanded },
            )
            .semantics { stateDescription = expandedState }
            .padding(horizontal = 18.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
          ) {
            Text(
              text = stringResource(R.string.install_live_logs),
              style = MaterialTheme.typography.titleSmall,
              color = colors.syntaxForeground,
            )
            if (!expanded) {
              val preview = logs.lastOrNull()?.render()
                ?: stringResource(R.string.install_logs_empty)
              Text(
                text = preview,
                style = MaterialTheme.typography.bodySmall,
                color = colors.mutedForeground,
                fontFamily = if (logs.isEmpty()) null else JetBrainsMono,
                fontSize = if (logs.isEmpty()) 12.sp else 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
          Text(
            text = toggleLabel,
            style = MaterialTheme.typography.labelMedium,
            color = colors.primary,
            maxLines = 1,
          )
          ExpandGlyph(expanded = expanded, color = colors.syntaxForeground)
        }
        if (expanded) {
          DividerLine()
          LogLinesView(
            logs = logs,
            emptyText = stringResource(R.string.install_logs_empty),
            modifier = Modifier
              .fillMaxWidth()
              .height(190.dp),
          )
        }
      }
    }
    Spacer(Modifier.height(6.dp))
    QuietButton(
      text = stringResource(R.string.install_cancel),
      onClick = { showCancelDialog = true },
      modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(24.dp))
  }

  if (showCancelDialog) {
    ConfirmDialog(
      title = stringResource(R.string.install_cancel_title),
      body = stringResource(R.string.install_cancel_body),
      confirmLabel = stringResource(R.string.install_cancel_confirm),
      dismissLabel = stringResource(R.string.install_cancel_keep),
      onConfirm = {
        showCancelDialog = false
        onCancel()
      },
      onDismiss = { showCancelDialog = false },
      destructive = true,
    )
  }
}

@Composable
private fun animationsEnabled(): Boolean {
  val context = LocalContext.current
  return remember(context) {
    try {
      Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
      ) > 0f
    } catch (e: Settings.SettingNotFoundException) {
      true
    }
  }
}

@Composable
private fun ProgressBlob(
  percent: Int?,
  subline: String,
  modifier: Modifier = Modifier,
) {
  val colors = OpenChamberPalette.current
  val phase = if (animationsEnabled()) {
    val transition = rememberInfiniteTransition(label = "blob")
    val value by transition.animateFloat(
      initialValue = 0f,
      targetValue = (2 * PI).toFloat(),
      animationSpec = infiniteRepeatable(
        animation = tween(durationMillis = 6400, easing = LinearEasing),
        repeatMode = RepeatMode.Restart,
      ),
      label = "blob phase",
    )
    value
  } else {
    0f
  }
  Box(
    modifier = modifier,
    contentAlignment = Alignment.Center,
  ) {
    Canvas(Modifier.matchParentSize()) {
      val center = Offset(size.width / 2f, size.height / 2f)
      val baseRadius = minOf(size.width, size.height) * 0.435f
      val steps = 96
      val path = Path()
      for (index in 0..steps) {
        val angle = (index.toFloat() / steps.toFloat()) * (2f * PI.toFloat())
        val wobble = 1f +
          0.055f * sin(3f * angle + phase) +
          0.028f * cos(2f * angle - phase * 0.65f)
        val radius = baseRadius * wobble
        val x = center.x + radius * cos(angle)
        val y = center.y + radius * sin(angle)
        if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
      }
      path.close()
      drawPath(path, colors.primaryContainer)
      drawPath(
        path,
        colors.primary,
        style = Stroke(width = 2.dp.toPx(), join = StrokeJoin.Round),
      )
    }
    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(4.dp),
      modifier = Modifier.padding(horizontal = 26.dp),
    ) {
      Text(
        text = percent?.let { "$it%" } ?: "…",
        fontFamily = JakartaSans,
        fontWeight = FontWeight.Bold,
        fontSize = 38.sp,
        lineHeight = 42.sp,
        color = colors.foreground,
        maxLines = 1,
      )
      Text(
        text = subline,
        fontFamily = JetBrainsMono,
        fontSize = 11.sp,
        lineHeight = 15.sp,
        color = colors.mutedForeground,
        textAlign = TextAlign.Center,
        maxLines = 2,
      )
    }
  }
}

@Composable
private fun WavyProgress(
  fraction: Float?,
  modifier: Modifier = Modifier,
) {
  val colors = OpenChamberPalette.current
  val animated = animationsEnabled()
  val phase = if (animated) {
    val transition = rememberInfiniteTransition(label = "wave")
    val value by transition.animateFloat(
      initialValue = 0f,
      targetValue = (2 * PI).toFloat(),
      animationSpec = infiniteRepeatable(
        animation = tween(durationMillis = 1800, easing = LinearEasing),
        repeatMode = RepeatMode.Restart,
      ),
      label = "wave phase",
    )
    value
  } else {
    0f
  }
  val progressInfo = if (fraction == null) {
    ProgressBarRangeInfo.Indeterminate
  } else {
    ProgressBarRangeInfo(fraction.coerceIn(0f, 1f), 0f..1f)
  }
  Canvas(
    modifier = modifier
      .height(26.dp)
      .semantics { progressBarRangeInfo = progressInfo },
  ) {
    val stroke = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
    val centerY = size.height / 2f
    val amplitude = 4.dp.toPx()
    val cycles = 4.5f
    fun wavePath(): Path {
      val path = Path()
      val maxX = size.width
      val step = 2.dp.toPx().coerceAtLeast(2f)
      var x = 0f
      var first = true
      while (x <= maxX) {
        val angle = (x / maxX) * cycles * (2f * PI.toFloat()) + phase
        val y = centerY + amplitude * sin(angle)
        if (first) {
          path.moveTo(x, y)
          first = false
        } else {
          path.lineTo(x, y)
        }
        x += step
      }
      return path
    }
    val path = wavePath()
    drawPath(path, colors.border, style = stroke)
    if (fraction != null) {
      val width = size.width * fraction.coerceIn(0f, 1f)
      if (width > 0f) {
        clipRect(left = 0f, top = 0f, right = width, bottom = size.height) {
          drawPath(path, colors.primary, style = stroke)
        }
      }
    } else {
      val normalized = if (animated) phase / (2f * PI.toFloat()) else 0.3f
      val window = 0.34f
      val start = normalized * (1f + window) - window
      val left = (start * size.width).coerceIn(0f, size.width)
      val right = ((start + window) * size.width).coerceIn(0f, size.width)
      if (right > left) {
        clipRect(left = left, top = 0f, right = right, bottom = size.height) {
          drawPath(path, colors.primary, style = stroke)
        }
      }
    }
  }
}
