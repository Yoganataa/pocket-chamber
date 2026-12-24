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
