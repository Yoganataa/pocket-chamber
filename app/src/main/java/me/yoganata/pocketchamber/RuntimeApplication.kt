package me.yoganata.pocketchamber

import android.app.Application
import android.webkit.WebView
import java.io.File
import me.yoganata.pocketchamber.runtime.EnginePreferences
import me.yoganata.pocketchamber.runtime.ProjectDocuments
import me.yoganata.pocketchamber.runtime.ProjectStore
import me.yoganata.pocketchamber.runtime.RuntimeLayout
import me.yoganata.pocketchamber.runtime.ServerEngine
import me.yoganata.pocketchamber.runtime.SpeechRuntimeInstaller
import me.yoganata.pocketchamber.web.LocalPushService
import me.yoganata.pocketchamber.web.WebHostRouter
import me.yoganata.pocketchamber.web.WebNotificationCenter
import me.yoganata.pocketchamber.web.WebWindowStore

class RuntimeApplication : Application() {
  override fun onCreate() {
    super.onCreate()
    // Must run before the first WebView is created in this process.
    WebView.setWebContentsDebuggingEnabled(false)
  }

  val layout: RuntimeLayout by lazy { RuntimeLayout(this) }
  val preferences: EnginePreferences by lazy { EnginePreferences(this) }
  val webHostRouter: WebHostRouter by lazy { WebHostRouter() }
  val webWindowStore: WebWindowStore by lazy { WebWindowStore(this) }
  val webNotificationCenter: WebNotificationCenter by lazy { WebNotificationCenter(this) }
  val localPushService: LocalPushService by lazy { LocalPushService(this, webNotificationCenter) }
  val speechRuntimeInstaller: SpeechRuntimeInstaller by lazy { SpeechRuntimeInstaller(this, layout) }
  val engine: ServerEngine by lazy { ServerEngine(this, preferences, localPushService) }
  val projectStore: ProjectStore by lazy {
    ProjectStore(layout.workspaceDir, File(filesDir, "project-staging"))
  }
  val projectDocuments: ProjectDocuments by lazy { ProjectDocuments(this, projectStore) }
}
