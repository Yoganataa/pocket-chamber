package me.yoganata.pocketchamber

import android.app.Application
import java.io.File
import me.yoganata.pocketchamber.runtime.EnginePreferences
import me.yoganata.pocketchamber.runtime.ProjectDocuments
import me.yoganata.pocketchamber.runtime.ProjectStore
import me.yoganata.pocketchamber.runtime.RuntimeLayout
import me.yoganata.pocketchamber.runtime.ServerEngine

class RuntimeApplication : Application() {
  val layout: RuntimeLayout by lazy { RuntimeLayout(this) }
  val preferences: EnginePreferences by lazy { EnginePreferences(this) }
  val engine: ServerEngine by lazy { ServerEngine(this, preferences) }
  val projectStore: ProjectStore by lazy {
    ProjectStore(layout.workspaceDir, File(filesDir, "project-staging"))
  }
  val projectDocuments: ProjectDocuments by lazy { ProjectDocuments(this, projectStore) }
}
