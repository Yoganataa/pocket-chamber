package me.yoganata.pocketchamber.ui.app

import me.yoganata.pocketchamber.runtime.ProjectSummary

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
