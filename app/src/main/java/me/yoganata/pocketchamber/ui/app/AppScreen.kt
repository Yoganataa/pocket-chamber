package me.yoganata.pocketchamber.ui.app

import me.yoganata.pocketchamber.runtime.ProjectSummary
import me.yoganata.pocketchamber.runtime.SpeechInstallPhase

enum class AppScreen {
  Welcome,
  Install,
  Starting,
  BootFailed,
  Web,
  Logs,
  Projects,
  Settings,
  ServerStopped,
}

sealed interface WebAuthState {
  data object Idle : WebAuthState
  data class SigningIn(val port: Int) : WebAuthState
  data class Authenticated(val port: Int) : WebAuthState
  data class Failed(val port: Int, val message: String) : WebAuthState
}

sealed interface SettingsResult {
  data object Success : SettingsResult
  data class Failure(val message: String) : SettingsResult
}

data class ProjectMessage(
  val text: String,
  val isError: Boolean,
)

data class ProjectsUiState(
  val loading: Boolean = false,
  val projects: List<ProjectSummary> = emptyList(),
  val loadError: String? = null,
  val busyLabel: String? = null,
  val message: ProjectMessage? = null,
)

enum class OpenChamberOperationKind {
  UPDATE,
  SWITCH,
  ROLLBACK,
  DELETE,
}

data class InstalledVersionUi(
  val version: String,
  val sizeBytes: Long,
  val changelog: String,
  val releaseUrl: String?,
  val bundled: Boolean,
  val active: Boolean,
  val previous: Boolean,
  val installedAtEpochMs: Long,
)

data class CatalogVersionUi(
  val version: String,
  val minNodeVersion: String,
  val artifactSizeBytes: Long,
  val changelog: String,
  val releaseUrl: String,
  val installed: Boolean,
  val active: Boolean,
  val previous: Boolean,
  val compatibilityProblem: String?,
)

data class OpenChamberUpdateUiState(
  val installedVersion: String? = null,
  val previousVersion: String? = null,
  val versions: List<InstalledVersionUi> = emptyList(),
  val catalogEntries: List<CatalogVersionUi> = emptyList(),
  val nodeVersion: String? = null,
  val checking: Boolean = false,
  val checked: Boolean = false,
  val availableVersion: String? = null,
  val latestIncompatibleReason: String? = null,
  val operation: OpenChamberOperationKind? = null,
  val operationVersion: String? = null,
  val message: String? = null,
  val messageIsError: Boolean = false,
) {
  val busy: Boolean
    get() = checking || operation != null

  val installedBytes: Long
    get() = versions.sumOf { it.sizeBytes }
}

data class HostUpdateUi(
  val versionCode: Long,
  val versionName: String,
  val sizeBytes: Long,
  val changelog: String,
  val releaseUrl: String,
)

data class HostUpdateUiState(
  val installedVersionName: String? = null,
  val installedVersionCode: Long? = null,
  val checking: Boolean = false,
  val checked: Boolean = false,
  val available: HostUpdateUi? = null,
  val downloading: Boolean = false,
  val progressDone: Long = 0L,
  val progressTotal: Long = 0L,
  val installing: Boolean = false,
  val message: String? = null,
  val messageIsError: Boolean = false,
) {
  val busy: Boolean
    get() = checking || downloading || installing
}

data class SpeechUiState(
  val installed: Boolean = false,
  val bytes: Long = 0L,
  val phase: SpeechInstallPhase? = null,
  val progressDone: Long = 0L,
  val progressTotal: Long = 0L,
  val extractingStep: Int = 0,
  val extractingTotal: Int = 0,
  val testing: Boolean = false,
  val removing: Boolean = false,
  val restartRequired: Boolean = false,
  val message: String? = null,
  val messageIsError: Boolean = false,
) {
  val busy: Boolean
    get() = phase != null || testing || removing
}
