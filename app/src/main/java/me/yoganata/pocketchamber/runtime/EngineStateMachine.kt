package me.yoganata.pocketchamber.runtime

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Owns the public engine state and keeps transitions explicit and testable. */
class EngineStateMachine(initial: EngineState) {
  private val _state = MutableStateFlow(initial)
  val state: StateFlow<EngineState> = _state.asStateFlow()

  fun installing(
    stage: InstallStage,
    percent: Int?,
    doneBytes: Long,
    totalBytes: Long,
    detail: String = "",
  ) {
    _state.value = EngineState.Installing(
      percent = percent?.coerceIn(0, 100),
      doneBytes = doneBytes.coerceAtLeast(0),
      totalBytes = totalBytes.coerceAtLeast(0),
      stage = stage,
      detail = detail,
    )
  }

  fun updateInstallProgress(
    stage: InstallStage,
    percent: Int?,
    doneBytes: Long,
    totalBytes: Long,
    detail: String = "",
  ) {
    if (_state.value !is EngineState.Installing) return
    installing(stage, percent, doneBytes, totalBytes, detail)
  }

  fun updateInstallDetail(detail: String) {
    val current = _state.value as? EngineState.Installing ?: return
    _state.value = current.copy(detail = detail)
  }

  fun startingServer() {
    check(_state.value !is EngineState.NotInstalled) { "Cannot start server before runtime installation" }
    _state.value = EngineState.StartingServer
  }

  fun connecting(attempt: Int) {
    require(attempt >= 1) { "Attempt must be >= 1" }
    val current = _state.value
    check(current is EngineState.StartingServer || current is EngineState.Connecting) {
      "Cannot connect from $current"
    }
    _state.value = EngineState.Connecting(attempt)
  }

  fun ready(
    port: Int,
    openCodePort: Int,
    openChamberVersion: String,
    secure: Boolean,
  ) {
    require(port in 1..65535) { "Invalid server port $port" }
    require(openCodePort in 1..65535) { "Invalid OpenCode port $openCodePort" }
    check(_state.value is EngineState.Connecting) { "Cannot become ready from ${_state.value}" }
    _state.value = EngineState.Ready(
      port = port,
      openCodePort = openCodePort,
      openChamberVersion = openChamberVersion,
      secure = secure,
    )
  }

  fun stopped() {
    _state.value = EngineState.Stopped
  }

  fun error(step: String, cause: String, hint: String? = null) {
    require(step.isNotBlank()) { "Error step must not be blank" }
    require(cause.isNotBlank()) { "Error cause must not be blank" }
    _state.value = EngineState.Error(step = step, cause = cause, hint = hint)
  }
}
