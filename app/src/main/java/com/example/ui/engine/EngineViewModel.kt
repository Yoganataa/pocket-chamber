package com.example.ui.engine

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.example.RuntimeApplication
import com.example.runtime.EngineState
import com.example.runtime.LogLine
import com.example.runtime.RuntimeFailure
import com.example.runtime.ServerService
import kotlinx.coroutines.flow.StateFlow

class EngineViewModel(application: Application) : AndroidViewModel(application) {
  private val app = application as RuntimeApplication
  private val appContext = application.applicationContext
  private val engine = app.engine
  val state: StateFlow<EngineState> = engine.state
  val logs: StateFlow<List<LogLine>> = engine.logs
  val keepCpuAwake: StateFlow<Boolean> = app.preferences.keepCpuAwake

  fun start() {
    ServerService.start(appContext)
  }

  fun stop() {
    ServerService.stop(appContext)
  }

  fun reinstall() {
    ServerService.reinstall(appContext)
  }

  fun installCustomRuntime(url: String, sha256: String) {
    ServerService.installCustomRuntime(appContext, url, sha256)
  }

  fun setKeepCpuAwake(enabled: Boolean) {
    try {
      app.preferences.setKeepCpuAwake(enabled)
    } catch (e: RuntimeFailure) {
      engine.reportWarning(e.step, e.message ?: "Unable to save keep-awake setting.", e.hint)
    }
  }
}
