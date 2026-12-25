package me.yoganata.pocketchamber.ui.app

import android.app.Activity
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import me.yoganata.pocketchamber.R
import me.yoganata.pocketchamber.RuntimeApplication
import me.yoganata.pocketchamber.runtime.EngineState
import me.yoganata.pocketchamber.ui.components.ConfirmDialog
import me.yoganata.pocketchamber.ui.screens.BootFailedScreen
import me.yoganata.pocketchamber.ui.screens.InstallScreen
import me.yoganata.pocketchamber.ui.screens.LogsScreen
import me.yoganata.pocketchamber.ui.screens.ProjectsScreen
import me.yoganata.pocketchamber.ui.screens.QuickControlsSheet
import me.yoganata.pocketchamber.ui.screens.ServerStoppedScreen
import me.yoganata.pocketchamber.ui.screens.SettingsScreen
import me.yoganata.pocketchamber.ui.screens.StartingScreen
import me.yoganata.pocketchamber.ui.screens.WebHost
import me.yoganata.pocketchamber.ui.screens.WelcomeScreen
import me.yoganata.pocketchamber.ui.theme.OpenChamberPalette

private enum class ServerConfirmation { STOP, RESTART }

@Composable
fun AppRoot(viewModel: AppViewModel = viewModel()) {
  val colors = OpenChamberPalette.current
  val state by viewModel.state.collectAsStateWithLifecycle()
  val logs by viewModel.logs.collectAsStateWithLifecycle()
  val stack by viewModel.stack.collectAsStateWithLifecycle()
  val webAuth by viewModel.webAuth.collectAsStateWithLifecycle()
  val keepCpuAwake by viewModel.keepCpuAwake.collectAsStateWithLifecycle()
  val serverPort by viewModel.serverPort.collectAsStateWithLifecycle()
  val projectsState by viewModel.projects.collectAsStateWithLifecycle()
  val speechState by viewModel.speech.collectAsStateWithLifecycle()
  val updateState by viewModel.update.collectAsStateWithLifecycle()
  val hostUpdateState by viewModel.hostUpdate.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val resources = LocalResources.current
  val app = context.applicationContext as RuntimeApplication
  val activity = context as? Activity

  var quickControlsOpen by rememberSaveable { mutableStateOf(false) }
  var pendingConfirmation by remember { mutableStateOf<ServerConfirmation?>(null) }

  val top = stack.lastOrNull() ?: AppScreen.Welcome
  val keepWebMounted = stack.firstOrNull() == AppScreen.Web && state is EngineState.Ready

  LaunchedEffect(quickControlsOpen, top, state) {
    if (quickControlsOpen && (top != AppScreen.Web || state !is EngineState.Ready)) {
      quickControlsOpen = false
    }
  }
  LaunchedEffect(state) {
    if (state !is EngineState.Ready) pendingConfirmation = null
  }
  LaunchedEffect(top) {
    if (top == AppScreen.Settings) {
      if (!updateState.busy && !updateState.checked) {
        viewModel.refreshOpenChamberUpdate()
      }
      if (!hostUpdateState.busy && !hostUpdateState.checked) {
        viewModel.refreshHostUpdate(force = false)
      }
    }
  }

  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(colors.background),
  ) {
    if (keepWebMounted) {
      WebHost(
        authState = webAuth,
        active = top == AppScreen.Web,
        onRetryAuth = viewModel::prepareWebSession,
        onRequestRestart = { pendingConfirmation = ServerConfirmation.RESTART },
        onOpenControls = { quickControlsOpen = true },
        onExit = { activity?.moveTaskToBack(true) },
      )
      if (top != AppScreen.Web) {
        when (top) {
          AppScreen.Logs -> LogsScreen(
            logs = logs,
            onBack = { viewModel.goBack() },
            onClearLogs = viewModel::clearLogs,
          )
          AppScreen.Projects -> ProjectsScreen(
            state = projectsState,
            onBack = { viewModel.goBack() },
            onRefresh = viewModel::refreshProjects,
            onImportFolder = viewModel::importFolder,
            onImportZip = viewModel::importZip,
            onExport = viewModel::exportProject,
            onDismissMessage = viewModel::dismissProjectMessage,
          )
          AppScreen.Settings -> SettingsScreen(
            state = state,
            serverPort = serverPort,
            keepCpuAwake = keepCpuAwake,
            speech = speechState,
            update = updateState,
            hostUpdate = hostUpdateState,
            onBack = { viewModel.goBack() },
            onSavePort = viewModel::saveServerPort,
            onResetPassword = viewModel::resetUiPassword,
            onKeepCpuAwakeChange = viewModel::setKeepCpuAwake,
            onInstallSpeech = viewModel::installSpeechEngine,
            onRemoveSpeech = viewModel::removeSpeechEngine,
            onTestSpeech = viewModel::testSpeechEngine,
            onCheckUpdate = viewModel::refreshOpenChamberUpdate,
            onInstallVersion = viewModel::installOpenChamberVersion,
            onSwitchVersion = viewModel::switchOpenChamberVersion,
            onDeleteVersion = viewModel::deleteInstalledVersion,
            onCheckHostUpdate = { viewModel.refreshHostUpdate() },
            onInstallHostUpdate = viewModel::installHostUpdate,
            onRestartServer = viewModel::restartServer,
            onReinstallRuntime = viewModel::reinstallRuntime,
          )
          else -> Unit
        }
      }
      if (quickControlsOpen && top == AppScreen.Web) {
        val ready = state as? EngineState.Ready
        if (ready != null) {
          QuickControlsSheet(
            state = ready,
            logs = logs,
            onDismiss = { quickControlsOpen = false },
            onRestart = {
              quickControlsOpen = false
              pendingConfirmation = ServerConfirmation.RESTART
            },
            onOpenDesktopWindow = {
              quickControlsOpen = false
              if (!app.webWindowStore.openDesktopWindow(ready.port)) {
                Toast.makeText(
                  context,
                  resources.getString(R.string.quick_desktop_window_failed),
                  Toast.LENGTH_SHORT,
                ).show()
              }
            },
            onProjects = {
              quickControlsOpen = false
              viewModel.navigate(AppScreen.Projects)
            },
            onLogs = {
              quickControlsOpen = false
              viewModel.navigate(AppScreen.Logs)
            },
            onSettings = {
              quickControlsOpen = false
              viewModel.navigate(AppScreen.Settings)
            },
            onStop = {
              quickControlsOpen = false
              pendingConfirmation = ServerConfirmation.STOP
            },
          )
        }
      }
    } else {
      when (top) {
        AppScreen.Welcome -> WelcomeScreen(
          onSetup = viewModel::startSetup,
          onInstallCustomRuntime = viewModel::installCustomRuntime,
        )
        AppScreen.Install -> {
          val installing = state as? EngineState.Installing
          if (installing != null) {
            InstallScreen(
              state = installing,
              logs = logs,
              onCancel = viewModel::cancelWork,
            )
          }
        }
        AppScreen.Starting -> {
          if (state is EngineState.StartingServer || state is EngineState.Connecting) {
            StartingScreen(
              state = state,
              logs = logs,
              onCancel = viewModel::cancelWork,
            )
          }
        }
        AppScreen.BootFailed -> {
          val failed = state as? EngineState.Error
          if (failed != null) {
            BootFailedScreen(
              state = failed,
              logs = logs,
              onRetry = viewModel::retryStart,
            )
          }
        }
        AppScreen.ServerStopped -> ServerStoppedScreen(
          onStart = viewModel::startServer,
          onProjects = { viewModel.navigate(AppScreen.Projects) },
          onSettings = { viewModel.navigate(AppScreen.Settings) },
        )
        AppScreen.Logs -> LogsScreen(
          logs = logs,
          onBack = { viewModel.goBack() },
          onClearLogs = viewModel::clearLogs,
        )
        AppScreen.Projects -> ProjectsScreen(
          state = projectsState,
          onBack = { viewModel.goBack() },
          onRefresh = viewModel::refreshProjects,
          onImportFolder = viewModel::importFolder,
          onImportZip = viewModel::importZip,
          onExport = viewModel::exportProject,
          onDismissMessage = viewModel::dismissProjectMessage,
        )
        AppScreen.Settings -> SettingsScreen(
          state = state,
          serverPort = serverPort,
          keepCpuAwake = keepCpuAwake,
          speech = speechState,
          update = updateState,
          hostUpdate = hostUpdateState,
          onBack = { viewModel.goBack() },
          onSavePort = viewModel::saveServerPort,
          onResetPassword = viewModel::resetUiPassword,
          onKeepCpuAwakeChange = viewModel::setKeepCpuAwake,
          onInstallSpeech = viewModel::installSpeechEngine,
          onRemoveSpeech = viewModel::removeSpeechEngine,
          onTestSpeech = viewModel::testSpeechEngine,
          onCheckUpdate = viewModel::refreshOpenChamberUpdate,
          onInstallVersion = viewModel::installOpenChamberVersion,
          onSwitchVersion = viewModel::switchOpenChamberVersion,
          onDeleteVersion = viewModel::deleteInstalledVersion,
          onCheckHostUpdate = { viewModel.refreshHostUpdate() },
          onInstallHostUpdate = viewModel::installHostUpdate,
          onRestartServer = viewModel::restartServer,
          onReinstallRuntime = viewModel::reinstallRuntime,
        )
        AppScreen.Web -> Unit
      }
    }

    pendingConfirmation?.let { confirmation ->
      when (confirmation) {
        ServerConfirmation.STOP -> ConfirmDialog(
          title = stringResource(R.string.confirm_stop_title),
          body = stringResource(R.string.confirm_stop_body),
          confirmLabel = stringResource(R.string.confirm_stop_action),
          dismissLabel = stringResource(R.string.confirm_stop_keep),
          onConfirm = {
            pendingConfirmation = null
            viewModel.stopServer()
          },
          onDismiss = { pendingConfirmation = null },
          destructive = true,
        )
        ServerConfirmation.RESTART -> ConfirmDialog(
          title = stringResource(R.string.confirm_restart_title),
          body = stringResource(R.string.confirm_restart_body),
          confirmLabel = stringResource(R.string.confirm_restart_action),
          dismissLabel = stringResource(R.string.cancel),
          onConfirm = {
            pendingConfirmation = null
            viewModel.restartServer()
          },
          onDismiss = { pendingConfirmation = null },
        )
      }
    }
  }
}
