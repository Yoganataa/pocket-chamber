package me.yoganata.pocketchamber.ui.app

import android.app.Application
import android.net.Uri
import android.webkit.CookieManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.yoganata.pocketchamber.R
import me.yoganata.pocketchamber.RuntimeApplication
import me.yoganata.pocketchamber.runtime.EnginePreferences
import me.yoganata.pocketchamber.runtime.EngineState
import me.yoganata.pocketchamber.runtime.HostUpdateCheckResult
import me.yoganata.pocketchamber.runtime.HostUpdateManifest
import me.yoganata.pocketchamber.runtime.InstalledOpenChamberState
import me.yoganata.pocketchamber.runtime.InstalledOpenChamberVersion
import me.yoganata.pocketchamber.runtime.LogLine
import me.yoganata.pocketchamber.runtime.OpenChamberCatalogStatus
import me.yoganata.pocketchamber.runtime.ProjectSummary
import me.yoganata.pocketchamber.runtime.RuntimeFailure
import me.yoganata.pocketchamber.runtime.RuntimeInstaller
import me.yoganata.pocketchamber.runtime.SemanticVersion
import me.yoganata.pocketchamber.runtime.ServerService
import me.yoganata.pocketchamber.runtime.SpeechInstallPhase
import me.yoganata.pocketchamber.runtime.WebAuthResult
import me.yoganata.pocketchamber.runtime.WebSessionAuth
import me.yoganata.pocketchamber.runtime.isActiveWork

class AppViewModel(application: Application) : AndroidViewModel(application) {
  private val app = application as RuntimeApplication
  private val appContext = application.applicationContext
  private val engine = app.engine
  private val preferences = app.preferences
  private val installer = RuntimeInstaller(appContext, app.layout)
  private val speechInstaller = app.speechRuntimeInstaller
  private val updateClient = app.openChamberUpdateClient
  private val updateCenter = app.openChamberUpdateCenter
  private val sessionStore = app.localWebSessionStore
  private val hostUpdateCenter = app.hostUpdateCenter
  private val hostUpdateInstaller = app.hostUpdateInstaller

  val state: StateFlow<EngineState> = engine.state
  val logs: StateFlow<List<LogLine>> = engine.logs
  val keepCpuAwake: StateFlow<Boolean> = preferences.keepCpuAwake
  val serverPort: StateFlow<Int> = preferences.serverPort

  private val _stack = MutableStateFlow(listOf(initialScreen(engine.state.value)))
  val stack: StateFlow<List<AppScreen>> = _stack.asStateFlow()

  private val _webAuth = MutableStateFlow<WebAuthState>(WebAuthState.Idle)
  val webAuth: StateFlow<WebAuthState> = _webAuth.asStateFlow()
  private var authJob: Job? = null

  private val _projects = MutableStateFlow(ProjectsUiState())
  val projects: StateFlow<ProjectsUiState> = _projects.asStateFlow()

  private val _speech = MutableStateFlow(SpeechUiState())
  val speech: StateFlow<SpeechUiState> = _speech.asStateFlow()

  private val _update = MutableStateFlow(
    OpenChamberUpdateUiState(installedVersion = installer.installedOpenChamberVersion()),
  )
  val update: StateFlow<OpenChamberUpdateUiState> = _update.asStateFlow()

  private val initialHostVersion = try {
    app.hostUpdateClient.installedVersion()
  } catch (_: Exception) {
    null
  }
  private val _hostUpdate = MutableStateFlow(
    HostUpdateUiState(
      installedVersionName = initialHostVersion?.versionName,
      installedVersionCode = initialHostVersion?.versionCode,
    ),
  )
  val hostUpdate: StateFlow<HostUpdateUiState> = _hostUpdate.asStateFlow()
  private var latestHostUpdate: HostUpdateManifest? = null

  init {
    viewModelScope.launch(Dispatchers.IO) { refreshSpeechStatus() }
    viewModelScope.launch(Dispatchers.IO) { refreshInstalledVersions() }
    viewModelScope.launch {
      var previous: EngineState? = null
      engine.state.collect { current ->
        val prior = previous
        previous = current
        onEngineState(prior, current)
      }
    }
  }

  private fun refreshSpeechStatus() {
    if (_speech.value.busy) return
    try {
      val status = speechInstaller.status()
      _speech.update { it.copy(installed = status.installed, bytes = status.bytes) }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      engine.reportWarning("speech", "Unable to inspect the local speech engine: ${e.message ?: e::class.java.simpleName}")
    }
  }

  private fun runtimePresent(): Boolean = installer.isRuntimePresentQuick()

  private fun initialScreen(current: EngineState): AppScreen =
    when (current) {
      EngineState.NotInstalled -> AppScreen.Welcome
      is EngineState.Installing -> AppScreen.Install
      is EngineState.StartingServer, is EngineState.Connecting -> AppScreen.Starting
      is EngineState.Ready -> AppScreen.Web
      is EngineState.Error -> AppScreen.BootFailed
      EngineState.Stopped ->
        if (runtimePresent()) AppScreen.ServerStopped else AppScreen.Welcome
    }

  private fun onEngineState(previous: EngineState?, current: EngineState) {
    if (current !is EngineState.Ready) {
      authJob?.cancel()
      authJob = null
      _webAuth.value = WebAuthState.Idle
      _speech.update { it.copy(restartRequired = false) }
    }
    when (current) {
      EngineState.NotInstalled -> {
        sessionStore.clear()
        if (_stack.value != listOf(AppScreen.Welcome)) {
          replace(AppScreen.Welcome)
        }
      }
      is EngineState.Installing -> if (_stack.value.lastOrNull() != AppScreen.Install) {
        replace(AppScreen.Install)
      }
      is EngineState.StartingServer -> if (_stack.value.lastOrNull() != AppScreen.Starting) {
        replace(AppScreen.Starting)
      }
      is EngineState.Connecting -> if (_stack.value.lastOrNull() != AppScreen.Starting) {
        replace(AppScreen.Starting)
      }
      is EngineState.Ready -> {
        onServerReadyForUpdate(current)
        if (_stack.value.lastOrNull() != AppScreen.Web && !isWebOverlay(_stack.value)) {
          replace(AppScreen.Web)
        }
        if (previous !is EngineState.Ready || previous.port != current.port) {
          prepareWebSession(current.port)
        }
      }
      EngineState.Stopped -> {
        sessionStore.clear()
        onStoppedForUpdate()
        val destination = if (runtimePresent()) AppScreen.ServerStopped else AppScreen.Welcome
        if (_stack.value != listOf(destination)) replace(destination)
      }
      is EngineState.Error -> {
        sessionStore.clear()
        onErrorForUpdate(current)
        if (_stack.value != listOf(AppScreen.BootFailed)) {
          replace(AppScreen.BootFailed)
        }
      }
    }
  }

  private data class InstalledVersionSnapshot(
    val active: String?,
    val previous: String?,
    val versions: List<InstalledVersionUi>,
  )

  private fun buildInstalledVersions(state: InstalledOpenChamberState?): List<InstalledVersionUi> {
    if (state == null) return emptyList()
    return state.versions.map { record ->
      val cached = if (record.changelog.isBlank() || record.releaseUrl == null) {
        try {
          updateClient.cachedChangelog(record.version)
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          null
        }
      } else {
        null
      }
      InstalledVersionUi(
        version = record.version,
        sizeBytes = record.sizeBytes,
        changelog = record.changelog.ifBlank { cached?.changelog.orEmpty() },
        releaseUrl = record.releaseUrl ?: cached?.releaseUrl,
        bundled = record.bundled,
        active = record.version == state.activeVersion,
        previous = record.version == state.previousVersion,
        installedAtEpochMs = record.installedAtEpochMs,
      )
    }.sortedWith(
      compareByDescending<InstalledVersionUi> { item ->
        SemanticVersion.parse(item.version) ?: SemanticVersion(0, 0, 0)
      },
    )
  }

  private fun installedVersionSnapshot(): InstalledVersionSnapshot {
    val state = try {
      installer.versionState()
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      null
    }
    val active = state?.activeVersion ?: try {
      installer.installedOpenChamberVersion()
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      null
    }
    return InstalledVersionSnapshot(
      active = active,
      previous = state?.previousVersion,
      versions = buildInstalledVersions(state),
    )
  }

  private fun applyInstalledSnapshot(snapshot: InstalledVersionSnapshot) {
    _update.update { current ->
      val installedVersions = snapshot.versions.map { it.version }.toSet()
      current.copy(
        installedVersion = snapshot.active,
        previousVersion = snapshot.previous,
        versions = snapshot.versions,
        catalogEntries = current.catalogEntries.map { entry ->
          entry.copy(
            installed = entry.version in installedVersions,
            active = entry.version == snapshot.active,
            previous = entry.version == snapshot.previous,
          )
        },
      )
    }
  }

  private fun refreshInstalledVersions() {
    applyInstalledSnapshot(installedVersionSnapshot())
  }

  private fun reloadInstalledVersions() {
    viewModelScope.launch(Dispatchers.IO) { refreshInstalledVersions() }
  }

  private fun buildCatalogEntries(
    status: OpenChamberCatalogStatus,
    snapshot: InstalledVersionSnapshot,
  ): List<CatalogVersionUi> {
    val installedVersions = snapshot.versions.map { it.version }.toSet() +
      listOfNotNull(snapshot.active)
    return status.entries.map { entry ->
      CatalogVersionUi(
        version = entry.version,
        minNodeVersion = entry.minNodeVersion,
        artifactSizeBytes = entry.artifact.sizeBytes,
        changelog = entry.changelog,
        releaseUrl = entry.releaseUrl,
        installed = entry.version in installedVersions,
        active = entry.version == snapshot.active,
        previous = entry.version == snapshot.previous,
        compatibilityProblem = status.compatibilityProblem(entry),
      )
    }
  }

  private fun versionsMatch(expected: String?, actual: String): Boolean {
    if (expected == null) return false
    val expectedVersion = SemanticVersion.parse(expected)
    val actualVersion = SemanticVersion.parse(actual)
    return if (expectedVersion != null && actualVersion != null) {
      expectedVersion == actualVersion
    } else {
      expected == actual
    }
  }

  private fun versionWorkInProgress(): Boolean {
    if (_update.value.busy || engine.versionOperationStatus().running) return true
    return when (engine.state.value) {
      is EngineState.Installing, is EngineState.StartingServer, is EngineState.Connecting -> true
      else -> false
    }
  }

  private fun onServerReadyForUpdate(current: EngineState.Ready) {
    warmHostUpdateCheck()
    val operation = _update.value.operation
    val operationVersion = _update.value.operationVersion
    if (operation == null || operation == OpenChamberOperationKind.DELETE) {
      val changed = !versionsMatch(_update.value.installedVersion, current.openChamberVersion)
      if (changed) updateCenter.invalidate()
      _update.update { state ->
        if (!changed) {
          state
        } else {
          state.copy(
            installedVersion = current.openChamberVersion,
            checked = false,
            availableVersion = null,
            latestIncompatibleReason = null,
            message = null,
            messageIsError = false,
          )
        }
      }
      reloadInstalledVersions()
      viewModelScope.launch(Dispatchers.IO) {
        try {
          updateCenter.status()
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          // Auto-check failures stay quiet; Settings and the Web UI report errors on demand.
        }
      }
      return
    }
    val updated = versionsMatch(operationVersion, current.openChamberVersion)
    updateCenter.invalidate()
    _update.update { state ->
      val updateSucceeded = updated && operation == OpenChamberOperationKind.UPDATE
      state.copy(
        operation = null,
        operationVersion = null,
        installedVersion = current.openChamberVersion,
        availableVersion = if (updateSucceeded) null else state.availableVersion,
        latestIncompatibleReason = if (updateSucceeded) null else state.latestIncompatibleReason,
        checked = if (updateSucceeded) true else state.checked,
        message = appContext.getString(
          when {
            !updated -> R.string.settings_update_restored
            operation == OpenChamberOperationKind.ROLLBACK -> R.string.settings_version_rollback_success
            operation == OpenChamberOperationKind.SWITCH -> R.string.settings_version_switch_success
            else -> R.string.settings_update_success
          },
          current.openChamberVersion,
        ),
        messageIsError = !updated,
      )
    }
    reloadInstalledVersions()
  }

  private fun onStoppedForUpdate() {
    if (_update.value.operation != null) {
      _update.update {
        it.copy(
          operation = null,
          operationVersion = null,
          message = appContext.getString(R.string.settings_update_cancelled),
          messageIsError = true,
        )
      }
    }
    reloadInstalledVersions()
  }

  private fun onErrorForUpdate(state: EngineState.Error) {
    val operationStatus = engine.versionOperationStatus()
    if (_update.value.operation != null || operationStatus.failed) {
      _update.update {
        it.copy(
          operation = null,
          operationVersion = null,
          installedVersion = operationStatus.currentVersion ?: it.installedVersion,
          message = state.cause,
          messageIsError = true,
        )
      }
    }
    reloadInstalledVersions()
  }

  private fun isWebOverlay(stack: List<AppScreen>): Boolean =
    stack.size > 1 &&
      stack.first() == AppScreen.Web &&
      stack.last() in setOf(AppScreen.Logs, AppScreen.Projects, AppScreen.Settings)

  private fun replace(screen: AppScreen) {
    _stack.value = listOf(screen)
  }

  fun navigate(screen: AppScreen) {
    if (screen == AppScreen.Web) {
      _stack.value = listOf(AppScreen.Web)
      return
    }
    _stack.update { current ->
      if (current.lastOrNull() == screen) current else current + screen
    }
  }

  fun goBack(): Boolean {
    val current = _stack.value
    if (current.size <= 1) return false
    _stack.value = current.dropLast(1)
    return true
  }

  fun startSetup() {
    ServerService.start(appContext)
  }

  fun installCustomRuntime(url: String, sha256: String) {
    ServerService.installCustomRuntime(appContext, url, sha256)
  }

  fun startServer() {
    if (runtimePresent()) ServerService.restart(appContext) else ServerService.start(appContext)
  }

  fun retryStart() {
    if (runtimePresent()) ServerService.restart(appContext) else ServerService.start(appContext)
  }

  fun cancelWork() {
    ServerService.stop(appContext)
  }

  fun stopServer() {
    ServerService.stop(appContext)
  }

  fun restartServer() {
    ServerService.restart(appContext)
  }

  fun reinstallRuntime() {
    ServerService.reinstall(appContext)
  }

  fun refreshOpenChamberUpdate() {
    if (_update.value.busy || _update.value.checking) return
    _update.update { it.copy(checking = true, message = null, messageIsError = false) }
    viewModelScope.launch {
      try {
        val result = withContext(Dispatchers.IO) {
          val status = updateCenter.status(force = true)
          val snapshot = installedVersionSnapshot()
          val entries = buildCatalogEntries(status, snapshot)
          val installed = status.installedVersion ?: snapshot.active
          val latest = status.entries.firstOrNull()
          val installedSemver = installed?.let(SemanticVersion::parse)
          val hasUpdate = latest != null && installedSemver != null && latest.semanticVersion > installedSemver
          Triple(status, snapshot, entries) to Pair(installed, if (hasUpdate) latest else null)
        }
        val (core, availability) = result
        val (status, snapshot, entries) = core
        val (installed, availableEntry) = availability
        _update.update { state ->
          state.copy(
            checking = false,
            checked = true,
            installedVersion = installed,
            previousVersion = snapshot.previous,
            versions = snapshot.versions,
            catalogEntries = entries,
            nodeVersion = status.nodeVersion?.toString(),
            availableVersion = availableEntry?.version,
            latestIncompatibleReason = availableEntry?.let(status::compatibilityProblem),
            message = null,
            messageIsError = false,
          )
        }
      } catch (e: CancellationException) {
        _update.update { it.copy(checking = false) }
        throw e
      } catch (e: RuntimeFailure) {
        failUpdateCheck(
          appContext.getString(
            R.string.settings_update_check_failed,
            e.message ?: "Unable to check for OpenChamber updates.",
          ),
        )
      } catch (e: Exception) {
        failUpdateCheck(
          appContext.getString(
            R.string.settings_update_check_failed,
            "${e::class.java.simpleName}: ${e.message ?: "unable to check for updates"}",
          ),
        )
      }
    }
  }

  private fun failUpdateCheck(message: String) {
    _update.update {
      it.copy(
        checking = false,
        checked = true,
        availableVersion = null,
        latestIncompatibleReason = null,
        message = message,
        messageIsError = true,
      )
    }
  }

  private fun warmHostUpdateCheck() {
    val center = hostUpdateCenter
    viewModelScope.launch(Dispatchers.IO) {
      try {
        center.check()
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        // Auto-check failures stay quiet; Settings reports errors on demand.
      }
    }
  }

  fun refreshHostUpdate(force: Boolean = true) {
    if (_hostUpdate.value.busy) return
    _hostUpdate.update { it.copy(checking = true, message = null, messageIsError = false) }
    viewModelScope.launch {
      try {
        val result = withContext(Dispatchers.IO) { hostUpdateCenter.check(force = force) }
        when (result) {
          is HostUpdateCheckResult.UpToDate -> {
            latestHostUpdate = null
            _hostUpdate.update {
              it.copy(
                checking = false,
                checked = true,
                installedVersionName = result.installedVersionName,
                installedVersionCode = result.installedVersionCode,
                available = null,
                message = null,
                messageIsError = false,
              )
            }
          }
          is HostUpdateCheckResult.Available -> {
            val manifest = result.manifest
            latestHostUpdate = manifest
            _hostUpdate.update {
              it.copy(
                checking = false,
                checked = true,
                installedVersionName = result.installedVersionName,
                installedVersionCode = result.installedVersionCode,
                available = HostUpdateUi(
                  versionCode = manifest.versionCode,
                  versionName = manifest.versionName,
                  sizeBytes = manifest.artifact.sizeBytes,
                  changelog = manifest.changelog,
                  releaseUrl = manifest.releaseUrl,
                ),
                message = null,
                messageIsError = false,
              )
            }
          }
        }
      } catch (e: CancellationException) {
        _hostUpdate.update { it.copy(checking = false) }
        throw e
      } catch (e: RuntimeFailure) {
        failHostUpdateCheck(
          appContext.getString(
            R.string.settings_app_update_check_failed,
            e.message ?: "Unable to check for app updates.",
          ),
        )
      } catch (e: Exception) {
        failHostUpdateCheck(
          appContext.getString(
            R.string.settings_app_update_check_failed,
            "${e::class.java.simpleName}: ${e.message ?: "unable to check for app updates"}",
          ),
        )
      }
    }
  }

  private fun failHostUpdateCheck(message: String) {
    latestHostUpdate = null
    _hostUpdate.update {
      it.copy(
        checking = false,
        checked = true,
        available = null,
        message = message,
        messageIsError = true,
      )
    }
  }

  fun installHostUpdate() {
    if (_hostUpdate.value.busy) return
    val manifest = latestHostUpdate ?: return
    if (_hostUpdate.value.available?.versionCode != manifest.versionCode) return
    _hostUpdate.update {
      it.copy(
        downloading = true,
        progressDone = 0L,
        progressTotal = manifest.artifact.sizeBytes,
        message = null,
        messageIsError = false,
      )
    }
    viewModelScope.launch {
      try {
        if (!hostUpdateInstaller.canRequestPackageInstalls()) {
          hostUpdateInstaller.openInstallPermissionSettings()
          _hostUpdate.update {
            it.copy(
              downloading = false,
              message = appContext.getString(R.string.settings_app_update_permission_required),
              messageIsError = true,
            )
          }
          return@launch
        }
        val apkFile = withContext(Dispatchers.IO) {
          hostUpdateInstaller.downloadAndVerify(manifest) { done, total ->
            _hostUpdate.update { current ->
              current.copy(
                progressDone = done.coerceAtLeast(0L),
                progressTotal = if (total > 0L) total else manifest.artifact.sizeBytes,
              )
            }
          }
        }
        _hostUpdate.update {
          it.copy(
            downloading = false,
            installing = true,
            progressDone = manifest.artifact.sizeBytes,
            progressTotal = manifest.artifact.sizeBytes,
            message = null,
            messageIsError = false,
          )
        }
        if (engine.state.value.isActiveWork()) {
          ServerService.stop(appContext)
          val stopped = withTimeoutOrNull(SERVER_STOP_TIMEOUT_MS) {
            engine.state.first { !it.isActiveWork() }
          }
          if (stopped == null) {
            throw RuntimeFailure(
              "install",
              "The local server did not stop in time.",
              "Stop the server from Settings or quick controls and try the app update again.",
            )
          }
        }
        hostUpdateInstaller.launchInstaller(apkFile)
        _hostUpdate.update {
          it.copy(
            installing = false,
            message = appContext.getString(R.string.settings_app_update_installer_opened),
            messageIsError = false,
          )
        }
      } catch (e: CancellationException) {
        _hostUpdate.update { it.copy(downloading = false, installing = false) }
        throw e
      } catch (e: RuntimeFailure) {
        engine.reportWarning(e.step, e.message ?: "App update failed.", e.hint)
        failHostUpdateInstall(e.message ?: "App update failed.")
      } catch (e: Exception) {
        val detail = "${e::class.java.simpleName}: ${e.message ?: "app update failed"}"
        engine.reportWarning("install", detail)
        failHostUpdateInstall(detail)
      }
    }
  }

  private fun failHostUpdateInstall(detail: String) {
    _hostUpdate.update {
      it.copy(
        downloading = false,
        installing = false,
        message = appContext.getString(R.string.settings_app_update_install_failed, detail),
        messageIsError = true,
      )
    }
  }

  fun installOpenChamberVersion(version: String) {
    if (versionWorkInProgress()) return
    val current = _update.value
    val entry = current.catalogEntries.firstOrNull { it.version == version } ?: return
    entry.compatibilityProblem?.let { reason ->
      _update.update { it.copy(message = reason, messageIsError = true) }
      return
    }
    if (entry.active) return
    _update.update {
      it.copy(
        operation = OpenChamberOperationKind.UPDATE,
        operationVersion = version,
        message = null,
        messageIsError = false,
      )
    }
    ServerService.updateOpenChamber(appContext, version)
  }

  fun switchOpenChamberVersion(version: String, rollback: Boolean = false) {
    if (versionWorkInProgress()) return
    val target = _update.value.versions.firstOrNull { it.version == version } ?: return
    if (target.active) return
    _update.update {
      it.copy(
        operation = if (rollback) OpenChamberOperationKind.ROLLBACK else OpenChamberOperationKind.SWITCH,
        operationVersion = version,
        message = null,
        messageIsError = false,
      )
    }
    ServerService.switchOpenChamber(appContext, version, rollback)
  }

  fun deleteInstalledVersion(version: String) {
    if (versionWorkInProgress()) return
    val target = _update.value.versions.firstOrNull { it.version == version } ?: return
    if (target.active) return
    _update.update {
      it.copy(
        operation = OpenChamberOperationKind.DELETE,
        operationVersion = version,
        message = null,
        messageIsError = false,
      )
    }
    viewModelScope.launch {
      try {
        val result = withContext(Dispatchers.IO) {
          val state = installer.deleteInstalledVersion(version) { engine.appendSystemLog(it) }
          state to buildInstalledVersions(state)
        }
        val (state, versions) = result
        _update.update { current ->
          current.copy(
            operation = null,
            operationVersion = null,
            installedVersion = state.activeVersion,
            previousVersion = state.previousVersion,
            versions = versions,
            catalogEntries = current.catalogEntries.map { entry ->
              entry.copy(
                installed = versions.any { it.version == entry.version },
                active = entry.version == state.activeVersion,
                previous = entry.version == state.previousVersion,
              )
            },
            message = appContext.getString(R.string.settings_version_deleted, version),
            messageIsError = false,
          )
        }
      } catch (e: CancellationException) {
        _update.update { it.copy(operation = null, operationVersion = null) }
        throw e
      } catch (e: RuntimeFailure) {
        _update.update {
          it.copy(
            operation = null,
            operationVersion = null,
            message = e.message ?: "Unable to delete OpenChamber $version.",
            messageIsError = true,
          )
        }
      } catch (e: Exception) {
        _update.update {
          it.copy(
            operation = null,
            operationVersion = null,
            message = "${e::class.java.simpleName}: ${e.message ?: "unable to delete OpenChamber $version"}",
            messageIsError = true,
          )
        }
      }
    }
  }

  fun clearLogs() {
    engine.clearLogs()
  }

  fun installSpeechEngine() {
    val current = _speech.value
    if (current.busy || current.installed) return
    _speech.update {
      it.copy(
        phase = SpeechInstallPhase.DOWNLOADING,
        progressDone = 0L,
        progressTotal = 0L,
        extractingStep = 0,
        extractingTotal = 0,
        message = null,
        messageIsError = false,
      )
    }
    viewModelScope.launch {
      try {
        withContext(Dispatchers.IO) {
          speechInstaller.install(
            onProgress = { phase, done, total ->
              _speech.update { speech ->
                when (phase) {
                  SpeechInstallPhase.DOWNLOADING -> speech.copy(
                    phase = phase,
                    progressDone = done,
                    progressTotal = total,
                    extractingStep = 0,
                    extractingTotal = 0,
                  )
                  SpeechInstallPhase.EXTRACTING -> speech.copy(
                    phase = phase,
                    extractingStep = done.toInt(),
                    extractingTotal = total.toInt(),
                  )
                }
              }
            },
            onLog = { engine.appendSystemLog(it) },
          )
        }
        val status = withContext(Dispatchers.IO) { speechInstaller.status() }
        val serverReady = engine.state.value is EngineState.Ready
        val message = appContext.getString(
          if (serverReady) R.string.settings_speech_installed else R.string.settings_speech_installed_next_start,
        )
        _speech.update {
          it.copy(
            installed = status.installed,
            bytes = status.bytes,
            phase = null,
            progressDone = 0L,
            progressTotal = 0L,
            extractingStep = 0,
            extractingTotal = 0,
            restartRequired = serverReady,
            message = message,
            messageIsError = false,
          )
        }
      } catch (e: CancellationException) {
        _speech.update { it.copy(phase = null) }
        throw e
      } catch (e: RuntimeFailure) {
        engine.reportWarning(e.step, e.message ?: "Speech engine installation failed.", e.hint)
        failSpeechInstall(e.message ?: "Speech engine installation failed.")
      } catch (e: Exception) {
        val detail = "${e::class.java.simpleName}: ${e.message ?: "speech engine installation failed"}"
        engine.reportWarning("speech", detail)
        failSpeechInstall(detail)
      }
    }
  }

  private fun failSpeechInstall(detail: String) {
    _speech.update {
      it.copy(
        phase = null,
        progressDone = 0L,
        progressTotal = 0L,
        extractingStep = 0,
        extractingTotal = 0,
        message = appContext.getString(R.string.settings_speech_install_failed, detail),
        messageIsError = true,
      )
    }
  }

  fun removeSpeechEngine() {
    val current = _speech.value
    if (current.busy || !current.installed) return
    _speech.update {
      it.copy(removing = true, message = null, messageIsError = false)
    }
    viewModelScope.launch {
      try {
        withContext(Dispatchers.IO) {
          speechInstaller.remove { engine.appendSystemLog(it) }
        }
        val status = withContext(Dispatchers.IO) { speechInstaller.status() }
        val serverReady = engine.state.value is EngineState.Ready
        val message = appContext.getString(
          if (serverReady) R.string.settings_speech_removed else R.string.settings_speech_removed_next_start,
        )
        _speech.update {
          it.copy(
            installed = status.installed,
            bytes = status.bytes,
            removing = false,
            restartRequired = serverReady,
            message = message,
            messageIsError = false,
          )
        }
      } catch (e: CancellationException) {
        _speech.update { it.copy(removing = false) }
        throw e
      } catch (e: RuntimeFailure) {
        engine.reportWarning(e.step, e.message ?: "Unable to remove the speech engine.", e.hint)
        failSpeechRemove(e.message ?: "Unable to remove the speech engine.")
      } catch (e: Exception) {
        val detail = "${e::class.java.simpleName}: ${e.message ?: "speech engine removal failed"}"
        engine.reportWarning("speech", detail)
        failSpeechRemove(detail)
      }
    }
  }

  private fun failSpeechRemove(detail: String) {
    _speech.update {
      it.copy(
        removing = false,
        message = appContext.getString(R.string.settings_speech_remove_failed, detail),
        messageIsError = true,
      )
    }
  }

  fun testSpeechEngine() {
    val current = _speech.value
    if (current.busy || !current.installed) return
    _speech.update { it.copy(testing = true, message = null, messageIsError = false) }
    viewModelScope.launch {
      try {
        val summary = withContext(Dispatchers.IO) { speechInstaller.verify() }
        engine.appendSystemLog("[speech] Test passed: $summary")
        _speech.update {
          it.copy(
            testing = false,
            message = appContext.getString(R.string.settings_speech_test_success, summary),
            messageIsError = false,
          )
        }
      } catch (e: CancellationException) {
        _speech.update { it.copy(testing = false) }
        throw e
      } catch (e: RuntimeFailure) {
        engine.reportWarning(e.step, e.message ?: "Speech engine test failed.", e.hint)
        failSpeechTest(e.message ?: "Speech engine test failed.")
      } catch (e: Exception) {
        val detail = "${e::class.java.simpleName}: ${e.message ?: "speech engine test failed"}"
        engine.reportWarning("speech", detail)
        failSpeechTest(detail)
      }
    }
  }

  private fun failSpeechTest(detail: String) {
    _speech.update {
      it.copy(
        testing = false,
        message = appContext.getString(R.string.settings_speech_test_failed, detail),
        messageIsError = true,
      )
    }
  }

  fun setKeepCpuAwake(enabled: Boolean): String? =
    try {
      preferences.setKeepCpuAwake(enabled)
      null
    } catch (e: RuntimeFailure) {
      engine.reportWarning(e.step, e.message ?: "Unable to save the keep-awake preference.", e.hint)
      e.message ?: "Unable to save the keep-awake preference."
    }

  fun saveServerPort(port: Int): SettingsResult {
    if (!EnginePreferences.isValidServerPort(port)) {
      return SettingsResult.Failure(
        "Use a port between ${EnginePreferences.MIN_SERVER_PORT} and ${EnginePreferences.MAX_SERVER_PORT}.",
      )
    }
    return try {
      preferences.setServerPort(port)
      SettingsResult.Success
    } catch (e: RuntimeFailure) {
      engine.reportWarning(e.step, e.message ?: "Unable to save the server port.", e.hint)
      SettingsResult.Failure(e.message ?: "Unable to save the server port.")
    }
  }

  fun resetUiPassword(): SettingsResult =
    try {
      engine.resetUiPassword()
      SettingsResult.Success
    } catch (e: RuntimeFailure) {
      engine.reportWarning(e.step, e.message ?: "Unable to reset the UI password.", e.hint)
      SettingsResult.Failure(e.message ?: "Unable to reset the UI password.")
    }

  fun prepareWebSession(port: Int) {
    authJob?.cancel()
    _webAuth.value = WebAuthState.SigningIn(port)
    val baseUrl = "http://127.0.0.1:$port"
    authJob = viewModelScope.launch {
      CookieManager.getInstance().setAcceptCookie(true)
      val existing = CookieManager.getInstance().getCookie(baseUrl)
      if (!existing.isNullOrBlank()) {
        val valid = try {
          withContext(Dispatchers.IO) {
            WebSessionAuth.isSessionValid(port, existing) &&
              WebSessionAuth.sessionCookieFor(port, existing) != null
          }
        } catch (e: CancellationException) {
          throw e
        } catch (e: IOException) {
          false
        }
        if (valid) {
          WebSessionAuth.sessionCookieFor(port, existing)?.let { cookie ->
            sessionStore.set(port, cookie)
          }
          _webAuth.value = WebAuthState.Authenticated(port)
          return@launch
        }
      }
      val result = try {
        withContext(Dispatchers.IO) { engine.authenticateWebSession(port) }
      } catch (e: CancellationException) {
        throw e
      } catch (e: RuntimeFailure) {
        WebAuthResult.Failure(e.message ?: "Unable to read the saved UI password.")
      } catch (e: Exception) {
        WebAuthResult.Failure("${e::class.java.simpleName}: ${e.message ?: "sign-in failed"}")
      }
      when (result) {
        is WebAuthResult.Success -> {
          try {
            CookieManager.getInstance().setCookie(
              baseUrl,
              "${result.cookie.name}=${result.cookie.value}; Path=/; HttpOnly; SameSite=Strict",
            )
            CookieManager.getInstance().flush()
            sessionStore.set(port, result.cookie)
            _webAuth.value = WebAuthState.Authenticated(port)
          } catch (e: Exception) {
            failWebAuth(port, "Unable to store the browser session cookie: ${e.message ?: e::class.java.simpleName}")
          }
        }
        is WebAuthResult.Failure -> failWebAuth(port, result.message)
      }
    }
  }

  private fun failWebAuth(port: Int, message: String) {
    sessionStore.clear()
    engine.reportWarning("auth", message)
    _webAuth.value = WebAuthState.Failed(port, message)
  }

  fun refreshProjects() {
    val current = _projects.value
    if (current.loading) return
    if (current.busyLabel != null) return
    _projects.update { it.copy(loading = true, loadError = null) }
    viewModelScope.launch {
      try {
        val list = withContext(Dispatchers.IO) { app.projectStore.listProjects() }
        _projects.update { it.copy(loading = false, projects = list, loadError = null) }
      } catch (e: CancellationException) {
        throw e
      } catch (e: RuntimeFailure) {
        engine.reportWarning(e.step, e.message ?: "Unable to read projects.", e.hint)
        _projects.update {
          it.copy(loading = false, loadError = e.message ?: "Unable to read projects.")
        }
      } catch (e: Exception) {
        val message = describeProjectError(e, "Unable to read projects.")
        engine.reportWarning("projects", message)
        _projects.update { it.copy(loading = false, loadError = message) }
      }
    }
  }

  fun importFolder(uri: Uri) {
    performProjectOperation("Importing folder…") {
      val summary = app.projectDocuments.importFolder(uri)
      ProjectMessage(
        "Imported \"${summary.name}\" (${fileCountLabel(summary.fileCount)}).",
        isError = false,
      )
    }
  }

  fun importZip(uri: Uri) {
    performProjectOperation("Importing .zip…") {
      val summary = app.projectDocuments.importZip(uri)
      ProjectMessage(
        "Imported \"${summary.name}\" (${fileCountLabel(summary.fileCount)}).",
        isError = false,
      )
    }
  }

  fun exportProject(name: String, uri: Uri) {
    performProjectOperation("Exporting \"$name\"…") {
      val summary = app.projectDocuments.exportProject(name, uri)
      val skipped = if (summary.skippedLinks > 0) {
        " Skipped ${symbolicLinkCountLabel(summary.skippedLinks)}."
      } else {
        ""
      }
      ProjectMessage(
        "Exported \"$name\" (${fileCountLabel(summary.files)}).$skipped",
        isError = false,
      )
    }
  }

  fun dismissProjectMessage() {
    _projects.update { it.copy(message = null) }
  }

  private fun performProjectOperation(
    busyLabel: String,
    operation: () -> ProjectMessage,
  ) {
    if (_projects.value.busyLabel != null) return
    _projects.update { it.copy(busyLabel = busyLabel, message = null) }
    viewModelScope.launch {
      val message = try {
        withContext(Dispatchers.IO) { operation() }
      } catch (e: CancellationException) {
        throw e
      } catch (e: RuntimeFailure) {
        engine.reportWarning(e.step, e.message ?: "Project operation failed.", e.hint)
        ProjectMessage(e.message ?: "Project operation failed.", isError = true)
      } catch (e: Exception) {
        val detail = describeProjectError(e, "Project operation failed.")
        engine.reportWarning("projects", detail)
        ProjectMessage(detail, isError = true)
      }
      var next = _projects.value.copy(busyLabel = null, message = message)
      if (!message.isError) {
        try {
          val list: List<ProjectSummary> =
            withContext(Dispatchers.IO) { app.projectStore.listProjects() }
          next = next.copy(projects = list, loadError = null, loading = false)
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          next = next.copy(
            loading = false,
            loadError = describeProjectError(e, "Unable to refresh the project list."),
          )
        }
      }
      _projects.value = next
    }
  }

  private fun describeProjectError(error: Throwable, fallback: String): String {
    val name = error::class.java.simpleName
    val detail = error.message?.takeIf { it.isNotBlank() }
    return if (detail == null) "$fallback ($name)" else "$detail"
  }

  private companion object {
    const val SERVER_STOP_TIMEOUT_MS = 20_000L
  }
}
