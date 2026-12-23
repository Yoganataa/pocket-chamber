package me.yoganata.pocketchamber.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import me.yoganata.pocketchamber.R
import me.yoganata.pocketchamber.ui.components.Logo
import me.yoganata.pocketchamber.ui.components.PrimaryButton
import me.yoganata.pocketchamber.ui.components.QuietButton
import me.yoganata.pocketchamber.ui.components.SecondaryButton
import me.yoganata.pocketchamber.ui.theme.OpenChamberPalette

@Composable
fun ServerStoppedScreen(
  onStart: () -> Unit,
  onProjects: () -> Unit,
  onSettings: () -> Unit,
) {
  val colors = OpenChamberPalette.current
  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(colors.background)
      .systemBarsPadding(),
  ) {
    Column(
      modifier = Modifier
        .align(Alignment.Center)
        .fillMaxWidth()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 24.dp, vertical = 20.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Logo(size = 104.dp, faded = true, contentDescription = null)
      Spacer(Modifier.height(22.dp))
      Text(
        text = stringResource(R.string.stopped_title),
        style = MaterialTheme.typography.headlineMedium,
        color = colors.foreground,
        textAlign = TextAlign.Center,
      )
      Spacer(Modifier.height(8.dp))
      Text(
        text = stringResource(R.string.stopped_body),
        style = MaterialTheme.typography.bodyMedium,
        color = colors.mutedForeground,
        textAlign = TextAlign.Center,
      )
      Spacer(Modifier.height(28.dp))
      PrimaryButton(
        text = stringResource(R.string.stopped_start),
        onClick = onStart,
      )
      Spacer(Modifier.height(10.dp))
      SecondaryButton(
        text = stringResource(R.string.stopped_projects),
        onClick = onProjects,
      )
      Spacer(Modifier.height(4.dp))
      QuietButton(
        text = stringResource(R.string.stopped_settings),
        onClick = onSettings,
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(min = 56.dp),
      )
    }
  }
}
