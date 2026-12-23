package me.yoganata.pocketchamber.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.yoganata.pocketchamber.R
import me.yoganata.pocketchamber.runtime.EngineState
import me.yoganata.pocketchamber.runtime.LogLine
import me.yoganata.pocketchamber.ui.components.AppCard
import me.yoganata.pocketchamber.ui.components.FailGlyph
import me.yoganata.pocketchamber.ui.components.LogPanel
import me.yoganata.pocketchamber.ui.components.PrimaryButton
import me.yoganata.pocketchamber.ui.components.SecondaryButton
import me.yoganata.pocketchamber.ui.components.SectionHeading
import me.yoganata.pocketchamber.ui.components.SetupStepsCard
import me.yoganata.pocketchamber.ui.components.failureStageLabel
import me.yoganata.pocketchamber.ui.components.setupStepsFor
import me.yoganata.pocketchamber.ui.theme.OpenChamberPalette

@Composable
fun BootFailedScreen(
  state: EngineState.Error,
  logs: List<LogLine>,
  onRetry: () -> Unit,
) {
  val colors = OpenChamberPalette.current
  val context = LocalContext.current
  val resources = LocalResources.current
  val clipboard = remember(context) {
    context.getSystemService(ClipboardManager::class.java)
  }
  var copied by remember { mutableStateOf(false) }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(colors.background)
      .systemBarsPadding()
      .verticalScroll(rememberScrollState())
      .padding(horizontal = 20.dp),
  ) {
    Spacer(Modifier.height(18.dp))
    Text(
      text = stringResource(R.string.failed_title),
      style = MaterialTheme.typography.headlineMedium,
      color = colors.foreground,
    )
    Spacer(Modifier.height(6.dp))
    Text(
      text = stringResource(R.string.failed_subtitle),
      style = MaterialTheme.typography.bodyMedium,
      color = colors.mutedForeground,
    )
    Spacer(Modifier.height(18.dp))
    AppCard(
      color = colors.errorContainer,
      borderColor = colors.error,
    ) {
      Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(
          verticalAlignment = Alignment.Top,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          FailureMark()
          Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Text(
              text = stringResource(R.string.failed_cause_title),
              style = MaterialTheme.typography.titleSmall,
              color = colors.foreground,
            )
            Text(
              text = state.cause,
              style = MaterialTheme.typography.bodyMedium,
              color = colors.foreground,
            )
            Text(
              text = stringResource(
                R.string.failed_stage_prefix,
                failureStageLabel(state.step),
              ),
              style = MaterialTheme.typography.bodySmall,
              color = colors.foreground,
            )
          }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Text(
            text = stringResource(R.string.failed_fix_title),
            style = MaterialTheme.typography.titleSmall,
            color = colors.foreground,
          )
          Text(
            text = state.hint?.takeIf { it.isNotBlank() }
              ?: stringResource(R.string.failed_fallback_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.foreground,
          )
        }
      }
    }
    Spacer(Modifier.height(18.dp))
    SetupStepsCard(steps = setupStepsFor(state))
    Spacer(Modifier.height(20.dp))
    SectionHeading(text = stringResource(R.string.failed_logs_title))
    Spacer(Modifier.height(10.dp))
    LogPanel(
      logs = logs,
      emptyText = stringResource(R.string.failed_logs_empty),
      modifier = Modifier
        .fillMaxWidth()
        .height(190.dp),
    )
    if (copied) {
      Spacer(Modifier.height(8.dp))
      Text(
        text = stringResource(R.string.failed_logs_copied),
        style = MaterialTheme.typography.bodySmall,
        color = colors.mutedForeground,
      )
    }
    Spacer(Modifier.height(16.dp))
    PrimaryButton(
      text = stringResource(R.string.failed_try_again),
      onClick = onRetry,
    )
    Spacer(Modifier.height(10.dp))
    SecondaryButton(
      text = stringResource(R.string.failed_copy_logs),
      onClick = {
        val text = logs.joinToString("\n") { it.render() }
        clipboard.setPrimaryClip(
          ClipData.newPlainText(resources.getString(R.string.failed_logs_title), text),
        )
        copied = true
      },
      enabled = logs.isNotEmpty(),
    )
    Spacer(Modifier.height(24.dp))
  }
}

@Composable
private fun FailureMark() {
  val colors = OpenChamberPalette.current
  Box(
    modifier = Modifier
      .size(30.dp)
      .background(colors.error, CircleShape),
    contentAlignment = Alignment.Center,
  ) {
    FailGlyph(color = colors.errorForeground, size = 15.dp)
  }
}
