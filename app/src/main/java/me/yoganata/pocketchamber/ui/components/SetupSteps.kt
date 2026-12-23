package me.yoganata.pocketchamber.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import me.yoganata.pocketchamber.R
import me.yoganata.pocketchamber.runtime.EngineState
import me.yoganata.pocketchamber.runtime.InstallStage
import me.yoganata.pocketchamber.ui.theme.AppShapes
import me.yoganata.pocketchamber.ui.theme.Dimens
import me.yoganata.pocketchamber.ui.theme.OpenChamberPalette

enum class StepStatus { DONE, ACTIVE, PENDING, FAILED }

data class SetupStep(
  val title: String,
  val status: StepStatus,
)

@Composable
fun setupStepsFor(state: EngineState): List<SetupStep> {
  val titles = listOf(
    stringResource(R.string.step_install_runtime),
    stringResource(R.string.step_start_server),
    stringResource(R.string.step_connect_ui),
  )
  fun steps(first: StepStatus, second: StepStatus, third: StepStatus) =
    listOf(
      SetupStep(titles[0], first),
      SetupStep(titles[1], second),
      SetupStep(titles[2], third),
    )
  return when (state) {
    is EngineState.Installing -> steps(StepStatus.ACTIVE, StepStatus.PENDING, StepStatus.PENDING)
    is EngineState.StartingServer -> steps(StepStatus.DONE, StepStatus.ACTIVE, StepStatus.PENDING)
    is EngineState.Connecting -> steps(StepStatus.DONE, StepStatus.DONE, StepStatus.ACTIVE)
    is EngineState.Ready -> steps(StepStatus.DONE, StepStatus.DONE, StepStatus.DONE)
    is EngineState.Error -> when (failurePhase(state.step)) {
      FailurePhase.INSTALL -> steps(StepStatus.FAILED, StepStatus.PENDING, StepStatus.PENDING)
      FailurePhase.SERVER -> steps(StepStatus.DONE, StepStatus.FAILED, StepStatus.PENDING)
      FailurePhase.CONNECT -> steps(StepStatus.DONE, StepStatus.DONE, StepStatus.FAILED)
    }
    EngineState.NotInstalled, EngineState.Stopped ->
      steps(StepStatus.PENDING, StepStatus.PENDING, StepStatus.PENDING)
  }
}

enum class FailurePhase { INSTALL, SERVER, CONNECT }

fun failurePhase(step: String): FailurePhase =
  when (step) {
    "assets", "download", "extract", "relocate", "install", "storage", "verify", "state", "cleanup" ->
      FailurePhase.INSTALL
    "port", "server", "security", "process", "secrets" -> FailurePhase.SERVER
    else -> FailurePhase.CONNECT
  }

@Composable
fun failureStageLabel(step: String): String =
  when (step) {
    "assets" -> stringResource(R.string.failure_stage_assets)
    "download" -> stringResource(R.string.failure_stage_download)
    "extract" -> stringResource(R.string.failure_stage_extract)
    "relocate" -> stringResource(R.string.failure_stage_relocate)
    "install" -> stringResource(R.string.failure_stage_install)
    "storage" -> stringResource(R.string.failure_stage_storage)
    "verify" -> stringResource(R.string.failure_stage_verify)
    "state" -> stringResource(R.string.failure_stage_state)
    "cleanup" -> stringResource(R.string.failure_stage_cleanup)
    "port" -> stringResource(R.string.failure_stage_port)
    "server" -> stringResource(R.string.failure_stage_server)
    "health" -> stringResource(R.string.failure_stage_health)
    "security" -> stringResource(R.string.failure_stage_security)
    "process" -> stringResource(R.string.failure_stage_process)
    "secrets" -> stringResource(R.string.failure_stage_secrets)
    else -> stringResource(R.string.failure_stage_unexpected)
  }

@Composable
fun installStageLabel(stage: InstallStage): String =
  when (stage) {
    InstallStage.PREPARING -> stringResource(R.string.stage_preparing)
    InstallStage.DOWNLOADING_RUNTIME -> stringResource(R.string.stage_downloading)
    InstallStage.EXTRACTING_RUNTIME -> stringResource(R.string.stage_extracting)
    InstallStage.RELOCATING_RUNTIME -> stringResource(R.string.stage_relocating)
    InstallStage.INSTALLING_OPENCHAMBER -> stringResource(R.string.stage_installing_packages)
    InstallStage.CLEANING_UP -> stringResource(R.string.stage_cleaning)
  }

@Composable
fun SetupStepsCard(
  steps: List<SetupStep>,
  modifier: Modifier = Modifier,
) {
  val colors = OpenChamberPalette.current
  Surface(
    color = colors.elevated,
    shape = AppShapes.Card,
    border = BorderStroke(1.dp, colors.border),
    modifier = modifier.fillMaxWidth(),
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
      verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      steps.forEach { step ->
        StepRow(step)
      }
    }
  }
}

@Composable
private fun StepRow(step: SetupStep) {
  val colors = OpenChamberPalette.current
  val statusText = when (step.status) {
    StepStatus.DONE -> stringResource(R.string.step_status_done)
    StepStatus.ACTIVE -> stringResource(R.string.step_status_active)
    StepStatus.PENDING -> stringResource(R.string.step_status_pending)
    StepStatus.FAILED -> stringResource(R.string.step_status_failed)
  }
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(min = Dimens.MinTouch)
      .padding(vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    StepIndicator(step.status)
    Text(
      text = step.title,
      style = MaterialTheme.typography.titleSmall,
      fontWeight = FontWeight.SemiBold,
      color = if (step.status == StepStatus.PENDING) colors.mutedForeground else colors.foreground,
      modifier = Modifier.weight(1f),
    )
    Text(
      text = statusText,
      style = MaterialTheme.typography.bodySmall,
      color = colors.mutedForeground,
    )
  }
}

@Composable
private fun StepIndicator(status: StepStatus) {
  val colors = OpenChamberPalette.current
  when (status) {
    StepStatus.DONE -> Box(
      modifier = Modifier
        .size(26.dp)
        .background(colors.success, CircleShape),
      contentAlignment = Alignment.Center,
    ) {
      CheckGlyph(color = colors.successForeground, size = 14.dp, strokeWidth = 2.dp)
    }
    StepStatus.ACTIVE -> Box(
      modifier = Modifier
        .size(26.dp)
        .background(colors.primaryContainer, CircleShape)
        .border(2.dp, colors.primary, CircleShape),
      contentAlignment = Alignment.Center,
    ) {
      Box(
        modifier = Modifier
          .size(8.dp)
          .background(colors.primary, CircleShape),
      )
    }
    StepStatus.FAILED -> Box(
      modifier = Modifier
        .size(26.dp)
        .background(colors.error, CircleShape),
      contentAlignment = Alignment.Center,
    ) {
      FailGlyph(color = colors.errorForeground, size = 13.dp)
    }
    StepStatus.PENDING -> Box(
      modifier = Modifier
        .size(26.dp)
        .border(1.5.dp, colors.mutedForeground, CircleShape),
    )
  }
}
