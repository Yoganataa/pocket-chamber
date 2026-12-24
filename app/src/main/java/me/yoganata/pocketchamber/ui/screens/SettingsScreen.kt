package me.yoganata.pocketchamber.ui.screens

import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import me.yoganata.pocketchamber.R
import me.yoganata.pocketchamber.runtime.EnginePreferences
import me.yoganata.pocketchamber.runtime.EngineState
import me.yoganata.pocketchamber.runtime.FileTrees
import me.yoganata.pocketchamber.runtime.SpeechInstallPhase
import me.yoganata.pocketchamber.ui.app.SettingsResult
import me.yoganata.pocketchamber.ui.app.SpeechUiState
import me.yoganata.pocketchamber.ui.components.AppCard
import me.yoganata.pocketchamber.ui.components.ConfirmDialog
import me.yoganata.pocketchamber.ui.components.DividerLine
import me.yoganata.pocketchamber.ui.components.PrimaryButton
import me.yoganata.pocketchamber.ui.components.SecondaryButton
import me.yoganata.pocketchamber.ui.components.SectionHeading
import me.yoganata.pocketchamber.ui.components.TopBar
import me.yoganata.pocketchamber.ui.components.fieldColors
import me.yoganata.pocketchamber.ui.theme.AppShapes
import me.yoganata.pocketchamber.ui.theme.Dimens
import me.yoganata.pocketchamber.ui.theme.OpenChamberPalette

@Composable
fun SettingsScreen(
  state: EngineState,
  serverPort: Int,
  keepCpuAwake: Boolean,
  speech: SpeechUiState,
  onBack: () -> Unit,
  onSavePort: (Int) -> SettingsResult,
  onResetPassword: () -> SettingsResult,
  onKeepCpuAwakeChange: (Boolean) -> String?,
  onInstallSpeech: () -> Unit,
  onRemoveSpeech: () -> Unit,
  onTestSpeech: () -> Unit,
  onRestartServer: () -> Unit,
  onReinstallRuntime: () -> Unit,
) {
  val colors = OpenChamberPalette.current
  val context = LocalContext.current
  val resources = LocalResources.current
  val appVersion = remember(context, resources) {
    try {
      val info = context.packageManager.getPackageInfo(context.packageName, 0)
      val name = info.versionName ?: resources.getString(R.string.settings_version_unknown)
      resources.getString(R.string.settings_version_format, name, info.longVersionCode)
    } catch (e: PackageManager.NameNotFoundException) {
      resources.getString(R.string.settings_version_unknown)
    }
  }
  var portInput by rememberSaveable { mutableStateOf(serverPort.toString()) }
  var portError by rememberSaveable { mutableStateOf<String?>(null) }
  var notice by rememberSaveable { mutableStateOf<String?>(null) }
  var actionError by rememberSaveable { mutableStateOf<String?>(null) }
  var pendingRestartBody by rememberSaveable { mutableStateOf<String?>(null) }
  var showResetPasswordDialog by rememberSaveable { mutableStateOf(false) }
  var showReinstallDialog by rememberSaveable { mutableStateOf(false) }
  var showRemoveSpeechDialog by rememberSaveable { mutableStateOf(false) }

  BackHandler(onBack = onBack)

  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(colors.background)
      .systemBarsPadding()
      .imePadding()
      .padding(horizontal = 20.dp),
  ) {
    Spacer(Modifier.height(8.dp))
    TopBar(title = stringResource(R.string.settings_title), onBack = onBack)
    val banner = actionError ?: notice
    if (banner != null) {
      AppCard(borderColor = if (actionError != null) colors.error else colors.success) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(
            text = banner,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.foreground,
          )
          TextButton(
            onClick = {
              notice = null
              actionError = null
            },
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
      Spacer(Modifier.height(10.dp))
    }
    LazyColumn(
      modifier = Modifier
        .fillMaxWidth()
        .weight(1f),
      contentPadding = PaddingValues(bottom = 28.dp),
      verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
      item {
        SettingsSection(title = stringResource(R.string.settings_section_server)) {
          OutlinedTextField(
            value = portInput,
            onValueChange = {
              portInput = it
              portError = null
              notice = null
              actionError = null
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.settings_port_label)) },
            supportingText = {
              Text(portError ?: stringResource(R.string.settings_port_supporting))
            },
            isError = portError != null,
            singleLine = true,
            shape = AppShapes.Field,
            colors = fieldColors(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
          )
          PrimaryButton(
            text = stringResource(R.string.settings_port_save),
            enabled = portInput.trim() != serverPort.toString(),
            onClick = {
              val parsed = portInput.trim().toIntOrNull()
              when {
                parsed == null -> {
                  portError = resources.getString(R.string.settings_port_invalid_number)
                }
                !EnginePreferences.isValidServerPort(parsed) -> {
                  portError = resources.getString(R.string.settings_port_invalid_range)
                }
                else -> {
                  portError = null
                  notice = null
                  actionError = null
                  if (parsed == serverPort) {
                    portInput = parsed.toString()
                    notice = if (state is EngineState.Ready && state.port == parsed) {
                      resources.getString(R.string.settings_port_running_note, parsed)
                    } else if (state is EngineState.Ready) {
                      resources.getString(R.string.settings_port_saved_restart, parsed)
                    } else {
                      resources.getString(R.string.settings_port_next_start, parsed)
                    }
                    return@PrimaryButton
                  }
                  when (val result = onSavePort(parsed)) {
                    SettingsResult.Success -> {
                      if (state is EngineState.Ready) {
                        notice = resources.getString(R.string.settings_port_saved_restart, parsed)
                        pendingRestartBody = resources.getString(
                          R.string.settings_restart_port_body,
                          state.port,
                          parsed,
                        )
                      } else {
                        notice = resources.getString(R.string.settings_port_next_start, parsed)
                      }
                    }
                    is SettingsResult.Failure -> {
                      actionError = resources.getString(R.string.settings_save_failed, result.message)
                    }
                  }
                }
              }
            },
          )
          val runningNote = when {
            state is EngineState.Ready && state.port != serverPort ->
              stringResource(R.string.settings_port_saved_restart, serverPort)
            state is EngineState.Ready ->
              stringResource(R.string.settings_port_running_note, state.port)
            else ->
              stringResource(R.string.settings_port_next_start, serverPort)
          }
          Text(
            text = runningNote,
            style = MaterialTheme.typography.bodySmall,
            color = colors.mutedForeground,
          )
        }
      }
      item {
        SettingsSection(title = stringResource(R.string.settings_section_access)) {
          Text(
            text = stringResource(R.string.settings_password_body),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.mutedForeground,
          )
          SecondaryButton(
            text = stringResource(R.string.settings_password_reset),
            onClick = { showResetPasswordDialog = true },
          )
        }
      }
      item {
        SettingsSection(title = stringResource(R.string.settings_section_power)) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .toggleable(
                value = keepCpuAwake,
                role = Role.Switch,
                onValueChange = { enabled ->
                  notice = null
                  actionError = null
                  val error = onKeepCpuAwakeChange(enabled)
                  if (error != null) {
                    actionError = resources.getString(R.string.settings_keep_awake_failed, error)
                  }
                },
              ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Column(
              modifier = Modifier.weight(1f),
              verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
              Text(
                text = stringResource(R.string.settings_keep_awake),
                style = MaterialTheme.typography.titleSmall,
                color = colors.foreground,
              )
              Text(
                text = stringResource(R.string.settings_keep_awake_detail),
                style = MaterialTheme.typography.bodySmall,
                color = colors.mutedForeground,
              )
            }
            Switch(
              checked = keepCpuAwake,
              onCheckedChange = null,
              colors = SwitchDefaults.colors(
                checkedThumbColor = colors.primaryForeground,
                checkedTrackColor = colors.primary,
                uncheckedThumbColor = colors.mutedForeground,
                uncheckedTrackColor = colors.elevated,
                uncheckedBorderColor = colors.mutedForeground,
              ),
            )
          }
        }
      }
      item {
        SettingsSection(title = stringResource(R.string.settings_section_speech)) {
          Text(
            text = stringResource(R.string.settings_speech_body),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.mutedForeground,
          )
          Text(
            text = if (speech.installed) {
              stringResource(
                R.string.settings_speech_status_installed,
                FileTrees.formatMegabytes(speech.bytes),
              )
            } else {
              stringResource(R.string.settings_speech_status_missing)
            },
            style = MaterialTheme.typography.titleSmall,
            color = if (speech.installed) colors.success else colors.foreground,
          )
          when (speech.phase) {
            SpeechInstallPhase.DOWNLOADING -> {
              val total = speech.progressTotal
              val done = if (total > 0L) speech.progressDone.coerceAtMost(total) else speech.progressDone
              Text(
                text = stringResource(
                  R.string.settings_speech_downloading,
                  FileTrees.formatMegabytes(done),
                  if (total > 0L) FileTrees.formatMegabytes(total) else "…",
                ),
                style = MaterialTheme.typography.bodySmall,
                color = colors.mutedForeground,
              )
              LinearProgressIndicator(
                progress = { if (total > 0L) done.toFloat() / total.toFloat() else 0f },
                modifier = Modifier
                  .fillMaxWidth()
                  .height(3.dp),
                color = colors.primary,
                trackColor = colors.muted,
              )
            }
            SpeechInstallPhase.EXTRACTING -> {
              Text(
                text = stringResource(
                  R.string.settings_speech_extracting,
                  speech.extractingStep,
                  speech.extractingTotal,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = colors.mutedForeground,
              )
              LinearProgressIndicator(
                progress = {
                  if (speech.extractingTotal > 0) {
                    speech.extractingStep.toFloat() / speech.extractingTotal.toFloat()
                  } else {
                    0f
                  }
                },
                modifier = Modifier
                  .fillMaxWidth()
                  .height(3.dp),
                color = colors.primary,
                trackColor = colors.muted,
              )
            }
            null -> Unit
          }
          if (speech.testing) {
            Text(
              text = stringResource(R.string.settings_speech_testing),
              style = MaterialTheme.typography.bodySmall,
              color = colors.mutedForeground,
            )
            LinearProgressIndicator(
              modifier = Modifier
                .fillMaxWidth()
                .height(3.dp),
              color = colors.primary,
              trackColor = colors.muted,
            )
          }
          if (speech.removing) {
            Text(
              text = stringResource(R.string.settings_speech_removing),
              style = MaterialTheme.typography.bodySmall,
              color = colors.mutedForeground,
            )
          }
          if (!speech.installed && speech.phase == null && !speech.removing) {
            PrimaryButton(
              text = stringResource(R.string.settings_speech_install),
              enabled = !speech.busy,
              onClick = onInstallSpeech,
            )
          }
          if (speech.installed) {
            SecondaryButton(
              text = stringResource(R.string.settings_speech_test),
              enabled = !speech.busy,
              onClick = onTestSpeech,
            )
            SecondaryButton(
              text = stringResource(R.string.settings_speech_remove),
              enabled = !speech.busy,
              onClick = { showRemoveSpeechDialog = true },
            )
          }
          speech.message?.let { message ->
            Text(
              text = message,
              style = MaterialTheme.typography.bodySmall,
              color = if (speech.messageIsError) colors.error else colors.success,
            )
          }
          if (speech.restartRequired && state is EngineState.Ready) {
            SecondaryButton(
              text = stringResource(R.string.settings_speech_restart),
              enabled = !speech.busy,
              onClick = {
                pendingRestartBody = resources.getString(R.string.settings_speech_restart_body)
              },
            )
          }
        }
      }
      item {
        SettingsSection(title = stringResource(R.string.settings_section_maintenance)) {
          Text(
            text = stringResource(R.string.settings_reinstall_body),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.mutedForeground,
          )
          SecondaryButton(
            text = stringResource(R.string.settings_reinstall),
            onClick = { showReinstallDialog = true },
          )
          Spacer(Modifier.height(2.dp))
          DividerLine()
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Text(
              text = stringResource(R.string.settings_version_title),
              style = MaterialTheme.typography.titleSmall,
              color = colors.foreground,
              modifier = Modifier.weight(1f),
            )
            Text(
              text = appVersion,
              style = MaterialTheme.typography.bodySmall,
              color = colors.mutedForeground,
              textAlign = TextAlign.End,
            )
          }
        }
      }
    }
  }

  if (showResetPasswordDialog) {
    ConfirmDialog(
      title = stringResource(R.string.settings_password_reset_title),
      body = stringResource(R.string.settings_password_reset_body),
      confirmLabel = stringResource(R.string.settings_password_reset_confirm),
      dismissLabel = stringResource(R.string.cancel),
      onConfirm = {
        showResetPasswordDialog = false
        notice = null
        actionError = null
        when (val result = onResetPassword()) {
          SettingsResult.Success -> {
            if (state is EngineState.Ready) {
              notice = resources.getString(R.string.settings_password_reset_restart)
              pendingRestartBody = resources.getString(R.string.settings_restart_password_body)
            } else {
              notice = resources.getString(R.string.settings_password_reset_next_start)
            }
          }
          is SettingsResult.Failure -> {
            actionError = resources.getString(R.string.settings_password_failed, result.message)
          }
        }
      },
      onDismiss = { showResetPasswordDialog = false },
    )
  }

  if (showReinstallDialog) {
    ConfirmDialog(
      title = stringResource(R.string.settings_reinstall_title),
      body = stringResource(R.string.settings_reinstall_dialog_body),
      confirmLabel = stringResource(R.string.settings_reinstall_confirm),
      dismissLabel = stringResource(R.string.cancel),
      onConfirm = {
        showReinstallDialog = false
        onReinstallRuntime()
      },
      onDismiss = { showReinstallDialog = false },
    )
  }

  if (showRemoveSpeechDialog) {
    ConfirmDialog(
      title = stringResource(R.string.settings_speech_remove_title),
      body = stringResource(R.string.settings_speech_remove_dialog_body),
      confirmLabel = stringResource(R.string.settings_speech_remove_confirm),
      dismissLabel = stringResource(R.string.cancel),
      onConfirm = {
        showRemoveSpeechDialog = false
        onRemoveSpeech()
      },
      onDismiss = { showRemoveSpeechDialog = false },
      destructive = true,
    )
  }

  pendingRestartBody?.let { body ->
    ConfirmDialog(
      title = stringResource(R.string.confirm_restart_title),
      body = body,
      confirmLabel = stringResource(R.string.confirm_restart_action),
      dismissLabel = stringResource(R.string.settings_restart_later),
      onConfirm = {
        pendingRestartBody = null
        onRestartServer()
      },
      onDismiss = { pendingRestartBody = null },
    )
  }
}

@Composable
private fun SettingsSection(
  title: String,
  content: @Composable ColumnScope.() -> Unit,
) {
  Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    SectionHeading(text = title)
    AppCard {
      Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
      )
    }
  }
}
