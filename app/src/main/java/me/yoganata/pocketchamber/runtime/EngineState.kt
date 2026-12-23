package me.yoganata.pocketchamber.runtime

enum class InstallStage {
  PREPARING,
  DOWNLOADING_RUNTIME,
  EXTRACTING_RUNTIME,
  RELOCATING_RUNTIME,
  INSTALLING_OPENCHAMBER,
  CLEANING_UP,
}

sealed interface EngineState {
  data object NotInstalled : EngineState

  data class Installing(
    val percent: Int?,
    val doneBytes: Long,
    val totalBytes: Long,
    val stage: InstallStage = InstallStage.PREPARING,
    val detail: String = "",
  ) : EngineState

  data object StartingServer : EngineState

  data class Connecting(val attempt: Int) : EngineState

  data class Ready(
    val port: Int,
    val openCodePort: Int,
    val openChamberVersion: String,
    val secure: Boolean,
  ) : EngineState {
    val url: String get() = "http://127.0.0.1:$port"
  }

  data object Stopped : EngineState

  data class Error(
    val step: String,
    val cause: String,
    val hint: String? = null,
  ) : EngineState
}

fun EngineState.isActiveWork(): Boolean =
  this is EngineState.Installing ||
    this is EngineState.StartingServer ||
    this is EngineState.Connecting ||
    this is EngineState.Ready
