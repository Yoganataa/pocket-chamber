package com.example

import android.app.Application
import com.example.runtime.EnginePreferences
import com.example.runtime.ServerEngine

class RuntimeApplication : Application() {
  val engine: ServerEngine by lazy { ServerEngine(this) }
  val preferences: EnginePreferences by lazy { EnginePreferences(this) }
}
