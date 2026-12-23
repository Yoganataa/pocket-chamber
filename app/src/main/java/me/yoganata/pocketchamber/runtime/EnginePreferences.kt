package me.yoganata.pocketchamber.runtime

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Persistent engine settings. "Keep CPU awake" defaults to on as required by Phase 2. */
class EnginePreferences(context: Context) {
  private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
  private val _keepCpuAwake = MutableStateFlow(prefs.getBoolean(KEY_KEEP_CPU_AWAKE, true))
  val keepCpuAwake: StateFlow<Boolean> = _keepCpuAwake.asStateFlow()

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

  companion object {
    const val PREFS_NAME = "engine_preferences"
    const val KEY_KEEP_CPU_AWAKE = "keep_cpu_awake"
  }
}
