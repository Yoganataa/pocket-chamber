package me.yoganata.pocketchamber.ui.screens

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.yoganata.pocketchamber.R
import me.yoganata.pocketchamber.runtime.ProjectSummary
import me.yoganata.pocketchamber.ui.app.ProjectsUiState
import me.yoganata.pocketchamber.ui.app.exportFileName
import me.yoganata.pocketchamber.ui.app.fileCountLabel
import me.yoganata.pocketchamber.ui.app.formatProjectSize
import me.yoganata.pocketchamber.ui.components.AppCard
import me.yoganata.pocketchamber.ui.components.PrimaryButton
import me.yoganata.pocketchamber.ui.components.SecondaryButton
import me.yoganata.pocketchamber.ui.components.SectionHeading
import me.yoganata.pocketchamber.ui.components.TopBar
import me.yoganata.pocketchamber.ui.theme.AppShapes
import me.yoganata.pocketchamber.ui.theme.Dimens
import me.yoganata.pocketchamber.ui.theme.OpenChamberPalette

@Composable
fun ProjectsScreen(
  state: ProjectsUiState,
  onBack: () -> Unit,
  onRefresh: () -> Unit,
  onImportFolder: (Uri) -> Unit,
  onImportZip: (Uri) -> Unit,
  onExport: (String, Uri) -> Unit,
  onDismissMessage: () -> Unit,
) {
  val colors = OpenChamberPalette.current
  var pendingExportName by rememberSaveable { mutableStateOf<String?>(null) }

  val folderLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.OpenDocumentTree(),
  ) { uri ->
    if (uri != null) onImportFolder(uri)
  }
  val zipLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.OpenDocument(),
  ) { uri ->
    if (uri != null) onImportZip(uri)
  }
  val exportLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.CreateDocument("application/zip"),
  ) { uri ->
    val name = pendingExportName
    pendingExportName = null
    if (uri != null && name != null) onExport(name, uri)
  }

  LaunchedEffect(Unit) { onRefresh() }
  BackHandler(onBack = onBack)

  val interactionBlocked = state.busyLabel != null

  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(colors.background)
      .systemBarsPadding()
      .padding(horizontal = 20.dp),
  ) {
    Spacer(Modifier.height(8.dp))
    TopBar(title = stringResource(R.string.projects_title), onBack = onBack)
    LazyColumn(
      modifier = Modifier
        .fillMaxWidth()
        .weight(1f),
      contentPadding = PaddingValues(bottom = 28.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      item {
        AppCard(borderColor = colors.warning) {
          Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
              text = stringResource(R.string.projects_warning_title),
              style = MaterialTheme.typography.titleSmall,
              color = colors.foreground,
            )
            Text(
              text = stringResource(R.string.projects_warning_body),
              style = MaterialTheme.typography.bodyMedium,
              color = colors.mutedForeground,
            )
          }
        }
      }
      item {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          PrimaryButton(
            text = stringResource(R.string.projects_import_folder),
            onClick = { folderLauncher.launch(null) },
            enabled = !interactionBlocked,
            modifier = Modifier.weight(1f),
          )
          SecondaryButton(
            text = stringResource(R.string.projects_import_zip),
            onClick = { zipLauncher.launch(arrayOf("*/*")) },
            enabled = !interactionBlocked,
            modifier = Modifier.weight(1f),
          )
        }
      }
      if (state.busyLabel != null) {
        item {
          AppCard {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.5.dp,
                color = colors.primary,
              )
              Text(
                text = state.busyLabel,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.foreground,
              )
            }
          }
        }
      }
      state.message?.let { message ->
        item {
          AppCard(borderColor = if (message.isError) colors.error else colors.success) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
              Text(
                text = message.text,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.foreground,
              )
              TextButton(
                onClick = onDismissMessage,
                modifier = Modifier
                  .align(Alignment.End)
                  .heightIn(min = Dimens.MinTouch),
                colors = ButtonDefaults.textButtonColors(contentColor = colors.primary),
              ) {
                Text(
                  text = stringResource(R.string.dismiss),
                  style = MaterialTheme.typography.labelMedium,
                )
              }
            }
          }
        }
      }
      item {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          SectionHeading(
            text = stringResource(R.string.projects_workspace_title),
            modifier = Modifier.weight(1f),
          )
          Text(
            text = if (state.projects.size == 1) {
              stringResource(R.string.projects_count_one)
            } else {
              stringResource(R.string.projects_count_other, state.projects.size)
            },
            style = MaterialTheme.typography.bodySmall,
            color = colors.mutedForeground,
          )
          TextButton(
            onClick = onRefresh,
            enabled = !state.loading && !interactionBlocked,
            modifier = Modifier.heightIn(min = Dimens.MinTouch),
            colors = ButtonDefaults.textButtonColors(
              contentColor = colors.primary,
              disabledContentColor = colors.mutedForeground,
            ),
          ) {
            Text(
              text = stringResource(R.string.projects_refresh),
              style = MaterialTheme.typography.labelMedium,
            )
          }
        }
      }
      if (state.loading && state.projects.isNotEmpty()) {
        item {
          LinearProgressIndicator(
            modifier = Modifier
              .fillMaxWidth()
              .height(3.dp),
            color = colors.primary,
            trackColor = colors.muted,
          )
        }
      }
      when {
        state.loading && state.projects.isEmpty() -> item { LoadingProjectsCard() }
        state.loadError != null && state.projects.isEmpty() -> item {
          LoadErrorCard(message = state.loadError, onRetry = onRefresh)
        }
        state.projects.isEmpty() -> item { EmptyProjectsCard() }
        else -> {
          if (state.loadError != null) {
            item {
              AppCard(borderColor = colors.error) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                  Text(
                    text = stringResource(R.string.projects_load_error_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.foreground,
                  )
                  Text(
                    text = state.loadError,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.mutedForeground,
                  )
                  TextButton(
                    onClick = onRefresh,
                    enabled = !state.loading && !interactionBlocked,
                    modifier = Modifier
                      .align(Alignment.End)
                      .heightIn(min = Dimens.MinTouch),
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.primary),
                  ) {
                    Text(
                      text = stringResource(R.string.projects_retry),
                      style = MaterialTheme.typography.labelMedium,
                    )
                  }
                }
              }
            }
          }
          items(state.projects, key = { it.name }) { project ->
            ProjectRow(
              project = project,
              enabled = !interactionBlocked,
              onExport = {
                pendingExportName = project.name
                exportLauncher.launch(exportFileName(project.name))
              },
            )
          }
        }
      }
    }
  }
}

@Composable
private fun ProjectRow(
  project: ProjectSummary,
  enabled: Boolean,
  onExport: () -> Unit,
) {
  val colors = OpenChamberPalette.current
  val exportLabel = stringResource(R.string.projects_export_description, project.name)
  Surface(
    color = colors.elevated,
    shape = AppShapes.Card,
    border = BorderStroke(1.dp, colors.border),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(18.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(3.dp),
      ) {
        Text(
          text = project.name,
          style = MaterialTheme.typography.titleMedium,
          color = colors.foreground,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = if (project.fileCount == 0) {
            stringResource(R.string.projects_empty_folder)
          } else {
            stringResource(
              R.string.projects_meta,
              fileCountLabel(project.fileCount),
              formatProjectSize(project.totalBytes),
            )
          },
          style = MaterialTheme.typography.bodySmall,
          color = colors.mutedForeground,
        )
      }
      OutlinedButton(
        onClick = onExport,
        enabled = enabled,
        modifier = Modifier
          .heightIn(min = Dimens.MinTouch)
          .semantics { contentDescription = exportLabel },
        shape = AppShapes.Secondary,
        border = BorderStroke(1.dp, if (enabled) colors.mutedForeground else colors.border),
        colors = ButtonDefaults.outlinedButtonColors(
          contentColor = colors.foreground,
          disabledContentColor = colors.mutedForeground,
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
      ) {
        Text(
          text = stringResource(R.string.projects_export),
          style = MaterialTheme.typography.labelMedium,
          fontWeight = FontWeight.SemiBold,
        )
      }
    }
  }
}

@Composable
private fun LoadingProjectsCard() {
  val colors = OpenChamberPalette.current
  AppCard {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      CircularProgressIndicator(
        modifier = Modifier.size(22.dp),
        strokeWidth = 2.5.dp,
        color = colors.primary,
      )
      Text(
        text = stringResource(R.string.projects_loading),
        style = MaterialTheme.typography.bodyMedium,
        color = colors.mutedForeground,
      )
    }
  }
}

@Composable
private fun LoadErrorCard(
  message: String,
  onRetry: () -> Unit,
) {
  val colors = OpenChamberPalette.current
  AppCard(borderColor = colors.error) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(
        text = stringResource(R.string.projects_load_error_title),
        style = MaterialTheme.typography.titleMedium,
        color = colors.foreground,
      )
      Text(
        text = message,
        style = MaterialTheme.typography.bodyMedium,
        color = colors.mutedForeground,
      )
      Spacer(Modifier.height(2.dp))
      PrimaryButton(
        text = stringResource(R.string.projects_retry),
        onClick = onRetry,
      )
    }
  }
}

@Composable
private fun EmptyProjectsCard() {
  val colors = OpenChamberPalette.current
  AppCard {
    Column(
      modifier = Modifier.fillMaxWidth(),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Text(
        text = stringResource(R.string.projects_empty_title),
        style = MaterialTheme.typography.titleMedium,
        color = colors.foreground,
        textAlign = TextAlign.Center,
      )
      Text(
        text = stringResource(R.string.projects_empty_body),
        style = MaterialTheme.typography.bodyMedium,
        color = colors.mutedForeground,
        textAlign = TextAlign.Center,
      )
    }
  }
}
