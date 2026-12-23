package me.yoganata.pocketchamber

import android.app.Application
import me.yoganata.pocketchamber.runtime.EnginePreferences
import me.yoganata.pocketchamber.runtime.ServerEngine

class RuntimeApplication : Application() {
  val engine: ServerEngine by lazy { ServerEngine(this) }
  val preferences: EnginePreferences by lazy { EnginePreferences(this) }
}
