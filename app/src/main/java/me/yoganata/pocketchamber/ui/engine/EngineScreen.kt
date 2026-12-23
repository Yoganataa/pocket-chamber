package me.yoganata.pocketchamber.ui.engine

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Switch
import me.yoganata.pocketchamber.R
import me.yoganata.pocketchamber.runtime.EngineState
import me.yoganata.pocketchamber.runtime.InstallStage
import me.yoganata.pocketchamber.runtime.LogLine
import me.yoganata.pocketchamber.runtime.LogSource
import me.yoganata.pocketchamber.runtime.isActiveWork
import me.yoganata.pocketchamber.ui.theme.OpenChamberPalette

@Composable
fun EngineScreen(
  state: EngineState,
  logs: List<LogLine>,
  keepCpuAwake: Boolean,
  onStart: () -> Unit,
  onStop: () -> Unit,
  onReinstall: () -> Unit,
  onInstallCustomRuntime: (String, String) -> Unit,
  onKeepCpuAwakeChange: (Boolean) -> Unit,
) {
  val colors = OpenChamberPalette.current
  val busy = state.isActiveWork()
  val canStart = state is EngineState.NotInstalled || state is EngineState.Stopped || state is EngineState.Error
  val installing = state as? EngineState.Installing
  val customInstallAllowed = state !is EngineState.Installing &&
    state !is EngineState.StartingServer &&
    state !is EngineState.Connecting
  var showCustom by rememberSaveable { mutableStateOf(false) }
  var customUrl by rememberSaveable { mutableStateOf("") }
  var customSha by rememberSaveable { mutableStateOf("") }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(colors.background)
      .systemBarsPadding()
      .padding(horizontal = 16.dp, vertical = 12.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Column {
      Text(
        text = stringResource(R.string.engine_title),
        color = colors.foreground,
        fontSize = 22.sp,
        fontWeight = FontWeight.Bold,
      )
      Text(
        text = stringResource(R.string.engine_subtitle),
        color = colors.mutedForeground,
        fontSize = 13.sp,
      )
    }

    Surface(
      color = colors.elevated,
      shape = RoundedCornerShape(20.dp),
      border = BorderStroke(1.dp, colors.border),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        StateSummary(state)
        if (installing != null) {
          if (installing.percent != null) {
            LinearProgressIndicator(
              progress = { installing.percent / 100f },
              color = colors.primary,
              trackColor = colors.muted,
              modifier = Modifier.fillMaxWidth(),
            )
          } else {
            LinearProgressIndicator(
              color = colors.primary,
              trackColor = colors.muted,
              modifier = Modifier.fillMaxWidth(),
            )
          }
        } else if (state is EngineState.StartingServer || state is EngineState.Connecting) {
          LinearProgressIndicator(
            color = colors.primary,
            trackColor = colors.muted,
            modifier = Modifier.fillMaxWidth(),
          )
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          if (canStart) {
            Button(
              onClick = onStart,
              modifier = Modifier.weight(1f).height(52.dp),
            ) {
              Text(
                when (state) {
                  is EngineState.NotInstalled -> stringResource(R.string.engine_start)
                  is EngineState.Error -> stringResource(R.string.engine_retry)
                  else -> stringResource(R.string.engine_start_installed)
                },
              )
            }
          }
          if (busy) {
            OutlinedButton(
              onClick = onStop,
              modifier = Modifier.weight(1f).height(52.dp),
            ) {
              Text(stringResource(R.string.engine_stop))
            }
          }
        }

        if (state is EngineState.Stopped || state is EngineState.Ready || state is EngineState.Error) {
          TextButton(onClick = onReinstall) {
            Text(stringResource(R.string.engine_reinstall))
          }
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = stringResource(R.string.engine_keep_awake),
              color = colors.foreground,
              fontSize = 14.sp,
              fontWeight = FontWeight.SemiBold,
            )
            Text(
              text = stringResource(R.string.engine_keep_awake_detail),
              color = colors.mutedForeground,
              fontSize = 12.sp,
            )
          }
          Switch(
            checked = keepCpuAwake,
            onCheckedChange = onKeepCpuAwakeChange,
          )
        }

        TextButton(onClick = { showCustom = !showCustom }) {
          Text(
            stringResource(
              if (showCustom) R.string.engine_custom_hide else R.string.engine_custom_show,
            ),
          )
        }
        if (showCustom) {
          Text(
            text = stringResource(R.string.engine_custom_hint),
            color = colors.mutedForeground,
            fontSize = 12.sp,
          )
          OutlinedTextField(
            value = customUrl,
            onValueChange = { customUrl = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.engine_custom_url)) },
            singleLine = true,
            enabled = customInstallAllowed,
          )
          OutlinedTextField(
            value = customSha,
            onValueChange = { customSha = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.engine_custom_sha256)) },
            singleLine = true,
            enabled = customInstallAllowed,
          )
          Button(
            onClick = { onInstallCustomRuntime(customUrl, customSha) },
            enabled = customInstallAllowed && customUrl.isNotBlank() && customSha.isNotBlank(),
            modifier = Modifier.fillMaxWidth().height(48.dp),
          ) {
            Text(stringResource(R.string.engine_custom_install))
          }
        }
      }
    }

    Text(
      text = stringResource(R.string.engine_logs_title),
      color = colors.foreground,
      fontSize = 14.sp,
      fontWeight = FontWeight.SemiBold,
    )

    LogPanel(
      logs = logs,
      modifier = Modifier.fillMaxWidth().weight(1f),
    )
  }
}

@Composable
private fun StateSummary(state: EngineState) {
  val colors = OpenChamberPalette.current
  when (state) {
    EngineState.NotInstalled ->
      StatusLine(stringResource(R.string.engine_status_not_installed), colors.mutedForeground)
    is EngineState.Installing -> {
      StatusLine(stageLabel(state.stage), colors.primary)
      val detail = state.detail.ifBlank { null }
      val progress = state.percent?.let { "$it%" }
      val line = listOfNotNull(progress, detail).joinToString(" · ")
      if (line.isNotBlank()) {
        Text(line, color = colors.mutedForeground, fontSize = 13.sp)
      }
    }
    EngineState.StartingServer ->
      StatusLine(stringResource(R.string.engine_status_starting), colors.primary)
    is EngineState.Connecting -> {
      StatusLine(stringResource(R.string.engine_status_connecting), colors.primary)
      Text(
        stringResource(R.string.engine_connecting_detail, state.attempt),
        color = colors.mutedForeground,
        fontSize = 13.sp,
      )
    }
    is EngineState.Ready -> {
      StatusLine(
        stringResource(R.string.engine_status_ready),
        colors.success,
        colors.successContainer,
      )
      Text(state.url, color = colors.foreground, fontSize = 18.sp, fontWeight = FontWeight.Bold)
      Text(
        stringResource(
          R.string.engine_ready_detail,
          state.openChamberVersion,
          state.openCodePort,
          state.secure.toString(),
        ),
        color = colors.mutedForeground,
        fontSize = 13.sp,
      )
    }
    EngineState.Stopped ->
      StatusLine(stringResource(R.string.engine_status_stopped), colors.mutedForeground)
    is EngineState.Error -> {
      StatusLine(stringResource(R.string.engine_status_error), colors.error, colors.errorContainer)
      Text(
        stringResource(R.string.engine_error_detail, state.step, state.cause),
        color = colors.error,
        fontSize = 13.sp,
      )
      state.hint?.let { hint ->
        Text(hint, color = colors.mutedForeground, fontSize = 12.sp)
      }
    }
  }
}

@Composable
private fun stageLabel(stage: InstallStage): String =
  when (stage) {
    InstallStage.PREPARING -> stringResource(R.string.engine_status_preparing)
    InstallStage.DOWNLOADING_RUNTIME -> stringResource(R.string.engine_install_downloading)
    InstallStage.EXTRACTING_RUNTIME -> stringResource(R.string.engine_install_extracting)
    InstallStage.RELOCATING_RUNTIME -> stringResource(R.string.engine_install_relocating)
    InstallStage.INSTALLING_OPENCHAMBER -> stringResource(R.string.engine_install_openchamber)
    InstallStage.CLEANING_UP -> stringResource(R.string.engine_install_cleaning)
  }

@Composable
private fun StatusLine(
  text: String,
  color: Color,
  container: Color? = null,
) {
  if (container != null) {
    Surface(color = container, shape = RoundedCornerShape(10.dp)) {
      Text(
        text = text,
        color = color,
        fontSize = 15.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
      )
    }
  } else {
    Text(text = text, color = color, fontSize = 15.sp, fontWeight = FontWeight.Bold)
  }
}

@Composable
private fun LogPanel(
  logs: List<LogLine>,
  modifier: Modifier = Modifier,
) {
  val colors = OpenChamberPalette.current
  val listState = rememberLazyListState()
  LaunchedEffect(logs.size) {
    if (logs.isNotEmpty()) {
      listState.scrollToItem(logs.lastIndex)
    }
  }
  Surface(
    color = colors.syntaxBackground,
    shape = RoundedCornerShape(16.dp),
    border = BorderStroke(1.dp, colors.border),
    modifier = modifier,
  ) {
    if (logs.isEmpty()) {
      Text(
        text = stringResource(R.string.engine_logs_empty),
        color = colors.mutedForeground,
        fontSize = 12.sp,
        modifier = Modifier.padding(14.dp),
      )
    } else {
      LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp),
      ) {
        itemsIndexed(logs) { _, line ->
          val color = when (line.source) {
            LogSource.STDOUT -> colors.syntaxForeground
            LogSource.STDERR -> colors.error
            LogSource.SYSTEM -> colors.mutedForeground
          }
          Text(
            text = line.render(),
            color = color,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            lineHeight = 15.sp,
          )
        }
      }
    }
  }
}
