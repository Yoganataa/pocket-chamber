package me.yoganata.pocketchamber.runtime

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Persistent engine settings: keep-awake (default on) and the preferred loopback server port. */
class EnginePreferences(context: Context) {
  private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
  private val _keepCpuAwake = MutableStateFlow(prefs.getBoolean(KEY_KEEP_CPU_AWAKE, true))
  val keepCpuAwake: StateFlow<Boolean> = _keepCpuAwake.asStateFlow()

  private val storedPort = prefs.getInt(KEY_SERVER_PORT, DEFAULT_SERVER_PORT)
  private val _serverPort = MutableStateFlow(
    if (isValidServerPort(storedPort)) storedPort else DEFAULT_SERVER_PORT,
  )
  val serverPort: StateFlow<Int> = _serverPort.asStateFlow()

  fun setKeepCpuAwake(enabled: Boolean) {
    if (!prefs.edit().putBoolean(KEY_KEEP_CPU_AWAKE, enabled).commit()) {
      throw RuntimeFailure(
        "settings",
        "Unable to save the keep-awake preference.",
        "Check available storage and retry.",
      )
    }
    _keepCpuAwake.value = enabled
  }

  fun setServerPort(port: Int) {
    require(isValidServerPort(port)) { "Server port must be between $MIN_SERVER_PORT and $MAX_SERVER_PORT" }
    if (!prefs.edit().putInt(KEY_SERVER_PORT, port).commit()) {
      throw RuntimeFailure(
        "settings",
        "Unable to save the server port.",
        "Check available storage and retry.",
      )
    }
    _serverPort.value = port
  }

  companion object {
    const val PREFS_NAME = "engine_preferences"
    const val KEY_KEEP_CPU_AWAKE = "keep_cpu_awake"
    const val KEY_SERVER_PORT = "server_port"
    const val DEFAULT_SERVER_PORT = 3000
    const val MIN_SERVER_PORT = 1024
    const val MAX_SERVER_PORT = 65535

    fun isValidServerPort(port: Int): Boolean = port in MIN_SERVER_PORT..MAX_SERVER_PORT
  }
}
