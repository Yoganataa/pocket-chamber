package me.yoganata.pocketchamber.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.yoganata.pocketchamber.R
import me.yoganata.pocketchamber.runtime.EngineState
import me.yoganata.pocketchamber.runtime.LogLine
import me.yoganata.pocketchamber.ui.components.Logo
import me.yoganata.pocketchamber.ui.components.LogPanel
import me.yoganata.pocketchamber.ui.components.SecondaryButton
import me.yoganata.pocketchamber.ui.components.SectionHeading
import me.yoganata.pocketchamber.ui.components.SetupStepsCard
import me.yoganata.pocketchamber.ui.components.setupStepsFor
import me.yoganata.pocketchamber.ui.theme.OpenChamberPalette

@Composable
fun StartingScreen(
  state: EngineState,
  logs: List<LogLine>,
  onCancel: () -> Unit,
) {
  val colors = OpenChamberPalette.current
  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(colors.background)
      .systemBarsPadding()
      .verticalScroll(rememberScrollState())
      .padding(horizontal = 20.dp),
  ) {
    Spacer(Modifier.height(20.dp))
    Column(
      modifier = Modifier.fillMaxWidth(),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Logo(size = 76.dp)
      Spacer(Modifier.height(16.dp))
      Text(
        text = stringResource(R.string.starting_title),
        style = MaterialTheme.typography.headlineMedium,
        color = colors.foreground,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
      )
      Spacer(Modifier.height(8.dp))
      Text(
        text = stringResource(R.string.starting_subtitle),
        style = MaterialTheme.typography.bodyMedium,
        color = colors.mutedForeground,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
      )
      if (state is EngineState.Connecting) {
        Spacer(Modifier.height(8.dp))
        Text(
          text = stringResource(R.string.starting_connecting, state.attempt),
          style = MaterialTheme.typography.labelMedium,
          color = colors.primary,
          textAlign = androidx.compose.ui.text.style.TextAlign.Center,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    }
    Spacer(Modifier.height(22.dp))
    SetupStepsCard(steps = setupStepsFor(state))
    Spacer(Modifier.height(22.dp))
    SectionHeading(text = stringResource(R.string.starting_short_log_title))
    Spacer(Modifier.height(10.dp))
    LogPanel(
      logs = logs.takeLast(5),
      emptyText = stringResource(R.string.starting_short_log_empty),
      modifier = Modifier
        .fillMaxWidth()
        .height(148.dp),
    )
    Spacer(Modifier.height(16.dp))
    SecondaryButton(
      text = stringResource(R.string.starting_cancel),
      onClick = onCancel,
    )
    Spacer(Modifier.height(24.dp))
  }
}
