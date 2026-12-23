package me.yoganata.pocketchamber.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.util.Locale
import me.yoganata.pocketchamber.R
import me.yoganata.pocketchamber.runtime.LogLine
import me.yoganata.pocketchamber.runtime.LogSource
import me.yoganata.pocketchamber.ui.components.CheckGlyph
import me.yoganata.pocketchamber.ui.components.LogPanel
import me.yoganata.pocketchamber.ui.components.SecondaryButton
import me.yoganata.pocketchamber.ui.components.SectionHeading
import me.yoganata.pocketchamber.ui.components.TopBar
import me.yoganata.pocketchamber.ui.theme.OpenChamberPalette

private enum class LogFilter { ALL, STDOUT, STDERR }

@Composable
fun LogsScreen(
  logs: List<LogLine>,
  onBack: () -> Unit,
  onClearLogs: () -> Unit,
) {
  val colors = OpenChamberPalette.current
  val context = LocalContext.current
  val resources = LocalResources.current
  val clipboard = remember(context) {
    context.getSystemService(ClipboardManager::class.java)
  }
  var filter by rememberSaveable { mutableStateOf(LogFilter.ALL) }
  var notice by rememberSaveable { mutableStateOf<String?>(null) }
  val filtered = when (filter) {
    LogFilter.ALL -> logs
    LogFilter.STDOUT -> logs.filter { it.source == LogSource.STDOUT }
    LogFilter.STDERR -> logs.filter { it.source == LogSource.STDERR }
  }
  val emptyText = when (filter) {
    LogFilter.ALL -> stringResource(R.string.logs_empty)
    LogFilter.STDOUT -> stringResource(R.string.logs_empty_stdout)
    LogFilter.STDERR -> stringResource(R.string.logs_empty_stderr)
  }
  val copiedTemplate = stringResource(R.string.logs_copied)
  val clearedText = stringResource(R.string.logs_cleared)

  BackHandler(onBack = onBack)

  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(colors.background)
      .systemBarsPadding()
      .padding(horizontal = 20.dp),
  ) {
    Spacer(Modifier.height(8.dp))
    TopBar(title = stringResource(R.string.logs_title), onBack = onBack)
    Text(
      text = stringResource(R.string.logs_count, filtered.size, logs.size),
      style = MaterialTheme.typography.bodySmall,
      color = colors.mutedForeground,
    )
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      FilterOption(
        label = stringResource(R.string.logs_filter_all),
        selected = filter == LogFilter.ALL,
        onClick = {
          filter = LogFilter.ALL
          notice = null
        },
      )
      FilterOption(
        label = stringResource(R.string.logs_filter_stdout),
        selected = filter == LogFilter.STDOUT,
        onClick = {
          filter = LogFilter.STDOUT
          notice = null
        },
      )
      FilterOption(
        label = stringResource(R.string.logs_filter_stderr),
        selected = filter == LogFilter.STDERR,
        onClick = {
          filter = LogFilter.STDERR
          notice = null
        },
      )
    }
    Spacer(Modifier.height(10.dp))
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      SecondaryButton(
        text = stringResource(R.string.logs_copy),
        onClick = {
          val text = filtered.joinToString("\n") { it.render() }
          clipboard.setPrimaryClip(
            ClipData.newPlainText(resources.getString(R.string.logs_title), text),
          )
          notice = String.format(Locale.US, copiedTemplate, filtered.size)
        },
        enabled = filtered.isNotEmpty(),
        modifier = Modifier.weight(1f),
      )
      SecondaryButton(
        text = stringResource(R.string.logs_clear),
        onClick = {
          onClearLogs()
          notice = clearedText
        },
        enabled = logs.isNotEmpty(),
        modifier = Modifier.weight(1f),
      )
    }
    if (notice != null) {
      Spacer(Modifier.height(8.dp))
      Text(
        text = notice.orEmpty(),
        style = MaterialTheme.typography.bodySmall,
        color = colors.mutedForeground,
      )
    }
    Spacer(Modifier.height(10.dp))
    key(filter) {
      LogPanel(
        logs = filtered,
        emptyText = emptyText,
        modifier = Modifier
          .fillMaxWidth()
          .weight(1f),
      )
    }
    Spacer(Modifier.height(16.dp))
  }
}

@Composable
private fun FilterOption(
  label: String,
  selected: Boolean,
  onClick: () -> Unit,
) {
  val colors = OpenChamberPalette.current
  FilterChip(
    selected = selected,
    onClick = onClick,
    label = { Text(text = label, style = MaterialTheme.typography.labelMedium) },
    leadingIcon = if (selected) {
      {
        CheckGlyph(color = colors.foreground, size = 14.dp, strokeWidth = 2.dp)
      }
    } else {
      null
    },
    modifier = Modifier.heightIn(min = 48.dp),
    border = FilterChipDefaults.filterChipBorder(
      enabled = true,
      selected = selected,
      borderColor = colors.mutedForeground,
      selectedBorderColor = colors.primary,
      borderWidth = 1.dp,
      selectedBorderWidth = 1.5.dp,
    ),
    colors = FilterChipDefaults.filterChipColors(
      containerColor = colors.subtle,
      labelColor = colors.foreground,
      selectedContainerColor = colors.primaryContainer,
      selectedLabelColor = colors.foreground,
    ),
  )
}
