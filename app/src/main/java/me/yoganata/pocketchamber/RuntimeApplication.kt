package me.yoganata.pocketchamber

import android.app.Application
import android.webkit.WebView
import java.io.File
import me.yoganata.pocketchamber.runtime.EnginePreferences
import me.yoganata.pocketchamber.runtime.EngineState
import me.yoganata.pocketchamber.runtime.HostUpdateCenter
import me.yoganata.pocketchamber.runtime.HostUpdateClient
import me.yoganata.pocketchamber.runtime.HostUpdateInstaller
import me.yoganata.pocketchamber.runtime.LocalWebSessionStore
import me.yoganata.pocketchamber.runtime.OpenChamberUpdateCenter
import me.yoganata.pocketchamber.runtime.OpenChamberUpdateClient
import me.yoganata.pocketchamber.runtime.ProjectDocuments
import me.yoganata.pocketchamber.runtime.ProjectStore
import me.yoganata.pocketchamber.runtime.RuntimeLayout
import me.yoganata.pocketchamber.runtime.ServerEngine
import me.yoganata.pocketchamber.runtime.ServerService
import me.yoganata.pocketchamber.runtime.SpeechRuntimeInstaller
import me.yoganata.pocketchamber.runtime.installedHostVersion
import me.yoganata.pocketchamber.web.LocalPushService
import me.yoganata.pocketchamber.web.OpenChamberWebUpdateEndpoint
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
  private val updatePublicKeyPem: String by lazy {
    assets.open(OpenChamberUpdateClient.PUBLIC_KEY_ASSET).bufferedReader().use { it.readText() }
  }
  val openChamberUpdateClient: OpenChamberUpdateClient by lazy {
    OpenChamberUpdateClient(
      layout = layout,
      publicKeyPem = updatePublicKeyPem,
    )
  }
  val openChamberUpdateCenter: OpenChamberUpdateCenter by lazy {
    OpenChamberUpdateCenter(openChamberUpdateClient)
  }
  val hostUpdateClient: HostUpdateClient by lazy {
    HostUpdateClient(
      manifestUrl = HostUpdateClient.MANIFEST_URL,
      publicKeyPem = updatePublicKeyPem,
      installedVersion = { installedHostVersion(this) },
    )
  }
  val hostUpdateCenter: HostUpdateCenter by lazy { HostUpdateCenter(hostUpdateClient) }
  val hostUpdateInstaller: HostUpdateInstaller by lazy { HostUpdateInstaller(this) }
  val localWebSessionStore: LocalWebSessionStore by lazy { LocalWebSessionStore() }
  val engine: ServerEngine by lazy {
    ServerEngine(this, preferences, localPushService, openChamberUpdateClient)
  }
  fun openChamberWebUpdateEndpoint(port: Int): OpenChamberWebUpdateEndpoint =
    OpenChamberWebUpdateEndpoint(
      port = port,
      sessionStore = localWebSessionStore,
      updateCenter = openChamberUpdateCenter,
      updateClient = openChamberUpdateClient,
      operationStatus = engine::versionOperationStatus,
      startInstall = { version -> ServerService.updateOpenChamber(this, version) },
      serverReady = { engine.state.value is EngineState.Ready },
    )

  val projectStore: ProjectStore by lazy {
    ProjectStore(layout.workspaceDir, File(filesDir, "project-staging"))
  }
  val projectDocuments: ProjectDocuments by lazy { ProjectDocuments(this, projectStore) }
}
