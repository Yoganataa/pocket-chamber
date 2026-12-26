package me.yoganata.pocketchamber.runtime

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import me.yoganata.pocketchamber.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RuntimeLayoutTest {
  @get:Rule
  val temp = TemporaryFolder()

  @Test
  fun environmentForcesActualNpmAndHonorsOverrides() {
    val layout = RuntimeLayout(ApplicationProvider.getApplicationContext<Context>())
    val runtimeRequire = "--require=${layout.runtimePreloadFile.absolutePath}"
    val environment = layout.environment()
    assertEquals("npm", environment["OPENCHAMBER_PACKAGE_MANAGER"])
    assertEquals(layout.dataDir.absolutePath, environment["OPENCHAMBER_DATA_DIR"])
    assertEquals(layout.workspaceDir.absolutePath, environment["OPENCHAMBER_OPENCODE_CWD"])
    assertFalse(environment.containsKey("OPENCODE_BINARY"))
    assertEquals("1", environment["OPENCODE_DISABLE_FFF"])
    assertEquals("1", environment["OPENCODE_DISABLE_FILEWATCHER"])
    assertEquals("true", environment["OPENCODE_DISABLE_AUTOUPDATE"])
    assertEquals(layout.ripgrepBinary.absolutePath, environment["OPENCODE_RIPGREP_PATH"])
    assertEquals(layout.ptySocketDir.absolutePath, environment["OPENCODE_PTY_SOCKET_DIR"])
    assertTrue(environment["OPENCODE_PTY_SOCKET_DIR"].orEmpty().startsWith(layout.filesRoot.absolutePath))
    assertEquals("mailto:pocketchamber@localhost", environment["OPENCHAMBER_VAPID_SUBJECT"])
    assertEquals(layout.certFile.absolutePath, environment["SSL_CERT_FILE"])
    assertEquals(layout.certDir.absolutePath, environment["SSL_CERT_DIR"])
    assertEquals(layout.bashBinary.absolutePath, environment["OPENCHAMBER_TERMINAL_SHELL"])
    assertEquals("/system/bin/sh", environment["SHELL"])
    assertEquals("${layout.usrDir.absolutePath}/bin:/system/bin", environment["PATH"])
    assertFalse(environment["PATH"].orEmpty().contains("/system/xbin"))
    assertEquals("--disable-warning=DEP0060 $runtimeRequire", environment["NODE_OPTIONS"])

    val overridden = layout.environment(mapOf("OPENCHAMBER_PACKAGE_MANAGER" to "npm-test"))
    assertEquals("npm-test", overridden["OPENCHAMBER_PACKAGE_MANAGER"])

    val existingBaseFlag = layout.environment(mapOf("NODE_OPTIONS" to "--disable-warning=DEP0060 --trace-warnings"))
    assertEquals(
      "$runtimeRequire --disable-warning=DEP0060 --trace-warnings",
      existingBaseFlag["NODE_OPTIONS"],
    )
  }

  @Test
  fun environmentOmitsSpeechPreloadWhenEngineIsMissing() {
    val layout = RuntimeLayout(ApplicationProvider.getApplicationContext<Context>())
    assertFalse(layout.speechEnginePresent())
    val environment = layout.environment()
    assertFalse(environment.containsKey("SPEECH_ENGINE_DIR"))
    assertEquals(
      "--disable-warning=DEP0060 --require=${layout.runtimePreloadFile.absolutePath}",
      environment["NODE_OPTIONS"],
    )
  }

  @Test
  fun environmentInjectsSpeechPreloadWhenEngineIsPresent() {
    val layout = RuntimeLayout(ApplicationProvider.getApplicationContext<Context>())
    createMinimalSpeechTree(layout)
    assertTrue(layout.speechEnginePresent())

    val environment = layout.environment()
    assertEquals(layout.speechDir.absolutePath, environment["SPEECH_ENGINE_DIR"])
    assertEquals(
      "--disable-warning=DEP0060 --require=${layout.runtimePreloadFile.absolutePath} " +
        "--require=${layout.speechPreloadFile.absolutePath}",
      environment["NODE_OPTIONS"],
    )
  }

  @Test
  fun environmentPreservesExistingNodeOptionsAndHonorsSpeechOverride() {
    val layout = RuntimeLayout(ApplicationProvider.getApplicationContext<Context>())
    createMinimalSpeechTree(layout)
    val runtimeRequire = "--require=${layout.runtimePreloadFile.absolutePath}"
    val speechRequire = "--require=${layout.speechPreloadFile.absolutePath}"

    val existing = layout.environment(mapOf("NODE_OPTIONS" to "--trace-warnings"))
    assertEquals(
      "--disable-warning=DEP0060 $runtimeRequire $speechRequire --trace-warnings",
      existing["NODE_OPTIONS"],
    )

    val alreadyPresent = layout.environment(
      mapOf("NODE_OPTIONS" to "--trace-warnings $speechRequire $runtimeRequire --disable-warning=DEP0060"),
    )
    assertEquals(
      "--trace-warnings $speechRequire $runtimeRequire --disable-warning=DEP0060",
      alreadyPresent["NODE_OPTIONS"],
    )

    val overridden = layout.environment(mapOf("SPEECH_ENGINE_DIR" to "/custom/speech"))
    assertEquals("/custom/speech", overridden["SPEECH_ENGINE_DIR"])
  }

  @Test
  fun bundledOpenCodePresenceRequiresServerAndAndroidAdapters() {
    val layout = RuntimeLayout(File(temp.root, "files"))
    assertFalse(layout.hasBundledOpenCodeServer())
    val requiredFiles = listOf(
      "node_modules/@openchamber/web/build/opencode-server/serve.mjs",
      "node_modules/@openchamber/web/build/opencode-server/assets/manifest.json",
      "node_modules/@openchamber/web/node_modules/@opencode/pty/package.json",
      "node_modules/@opencode/pty-android-arm64/bin/opencode-pty",
      "node_modules/@openchamber/web/node_modules/@lydell/node-pty/package.json",
      "node_modules/@lydell/node-pty-android-arm64/index.js",
      "node_modules/node-pty/package.json",
      "node_modules/node-pty/prebuilds/android-arm64/pty.node",
    )
    OpenChamberUpdateTestSupport.writeOpenChamberTree(layout.appDir, "2.12.0")
    assertTrue(layout.hasBundledOpenCodeServer())
    for (relative in requiredFiles) {
      val root = temp.newFolder()
      val probe = RuntimeLayout(root)
      OpenChamberUpdateTestSupport.writeOpenChamberTree(probe.appDir, "2.12.0")
      File(probe.appDir, relative).delete()
      assertFalse(relative, probe.hasBundledOpenCodeServer())
    }
    val shadow = File(layout.appDir, "node_modules/@openchamber/web/node_modules/node-pty")
    assertTrue(shadow.mkdirs() || shadow.isDirectory)
    assertFalse(layout.hasBundledOpenCodeServer())
    OpenChamberTree.removeShadowedNodePty(layout.appDir)
    assertFalse(shadow.exists())
    assertTrue(layout.hasBundledOpenCodeServer())
  }

  @Test
  fun ensureBaseDirectoriesWritesRuntimePreloadScript() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val layout = RuntimeLayout(context)
    layout.ensureBaseDirectories()
    assertTrue(layout.runtimePreloadFile.isFile)
    assertTrue(layout.ptySocketDir.isDirectory)
    val expected = context.resources.openRawResource(R.raw.runtime_preload).use { it.readBytes() }
    assertTrue(expected.isNotEmpty())
    assertTrue(expected.contentEquals(layout.runtimePreloadFile.readBytes()))

    layout.runtimePreloadFile.writeText("// stale preload")
    layout.ensureBaseDirectories()
    assertTrue(expected.contentEquals(layout.runtimePreloadFile.readBytes()))
  }

  @Test
  fun ensureBaseDirectoriesInstallsTerminalPromptAndPreservesBashrc() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val layout = RuntimeLayout(context)
    layout.ensureDir(layout.homeDir)
    layout.bashRcFile.writeText("# user shell config\nexport KEEP_ME=1\n")

    layout.ensureBaseDirectories()
    val expectedPrompt = context.resources.openRawResource(R.raw.terminal_prompt).use { it.readBytes() }
    assertTrue(expectedPrompt.isNotEmpty())
    assertTrue(expectedPrompt.contentEquals(layout.terminalPromptFile.readBytes()))

    val rc = layout.bashRcFile.readText()
    assertTrue(rc.contains("# user shell config\nexport KEEP_ME=1\n"))
    assertTrue(rc.indexOf("# user shell config") < rc.indexOf("# >>> terminal prompt >>>"))
    assertTrue(rc.trimEnd().endsWith("# <<< terminal prompt <<<"))
    assertEquals(1, rc.split("# >>> terminal prompt >>>").size - 1)
    assertTrue(rc.contains(". \"\$HOME/../terminal_prompt.sh\""))

    val userCustomized = rc + "export STILL_KEEP=1\n"
    layout.bashRcFile.writeText(userCustomized)
    layout.ensureBaseDirectories()
    val reloaded = layout.bashRcFile.readText()
    assertTrue(reloaded.contains("# user shell config\nexport KEEP_ME=1\n"))
    assertTrue(reloaded.contains("export STILL_KEEP=1\n"))
    assertTrue(reloaded.indexOf("export STILL_KEEP=1") < reloaded.indexOf("# >>> terminal prompt >>>"))
    assertEquals(1, reloaded.split("# >>> terminal prompt >>>").size - 1)
    layout.ensureBaseDirectories()
    assertEquals(reloaded, layout.bashRcFile.readText())

    layout.terminalPromptFile.writeText("# stale prompt")
    layout.ensureBaseDirectories()
    assertTrue(expectedPrompt.contentEquals(layout.terminalPromptFile.readBytes()))
    val promptScript = layout.terminalPromptFile.readText()
    assertTrue(promptScript.contains("if [ -n \"\${POCKET_NO_PROMPT:-}\" ]; then"))

    assertTrue(layout.bashRcFile.delete())
    layout.ensureBaseDirectories()
    val freshRc = layout.bashRcFile.readText()
    assertTrue(freshRc.startsWith("# >>> terminal prompt >>>\n"))
    assertTrue(freshRc.trimEnd().endsWith("# <<< terminal prompt <<<"))
    assertFalse(freshRc.contains("# user shell config"))
    assertEquals(1, freshRc.split("# >>> terminal prompt >>>").size - 1)
  }

  @Test
  fun ensureBaseDirectoriesMovesLegacyPromptBlockAfterUserBashrc() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val layout = RuntimeLayout(context)
    layout.ensureDir(layout.homeDir)
    layout.bashRcFile.writeText(
      "# >>> terminal prompt >>>\n" +
        "if [ -r \"\$HOME/../terminal_prompt.sh\" ]; then\n" +
        "  . \"\$HOME/../terminal_prompt.sh\"\n" +
        "fi\n" +
        "# <<< terminal prompt <<<\n\n" +
        "export KEEP_ME=1\n" +
        "PS1=\"CUSTOM> \"\n",
    )

    layout.ensureBaseDirectories()

    val rc = layout.bashRcFile.readText()
    assertTrue(rc.startsWith("export KEEP_ME=1\nPS1=\"CUSTOM> \"\n\n"))
    assertTrue(rc.endsWith("# <<< terminal prompt <<<\n"))
    assertTrue(rc.indexOf("PS1=\"CUSTOM> \"") < rc.indexOf("# >>> terminal prompt >>>"))
    assertEquals(1, rc.split("# >>> terminal prompt >>>").size - 1)
  }

  @Test
  fun ensureBaseDirectoriesCreatesCertificateDirectoryForInstalledRuntime() {
    val layout = RuntimeLayout(ApplicationProvider.getApplicationContext<Context>())
    layout.ensureBaseDirectories()
    assertFalse(layout.usrDir.exists())
    assertFalse(layout.certDir.exists())

    layout.ensureDir(layout.usrDir)
    layout.ensureBaseDirectories()
    assertTrue(layout.certDir.isDirectory)
  }

  @Test
  fun speechPresenceRequiresMarkerPreloadAndBothPackageEntries() {
    val layout = RuntimeLayout(ApplicationProvider.getApplicationContext<Context>())
    createMinimalSpeechTree(layout)
    assertTrue(layout.speechEnginePresent())

    layout.speechMarker.delete()
    assertFalse(layout.speechEnginePresent())
    layout.speechMarker.writeText("marker")
    assertTrue(layout.speechEnginePresent())

    layout.speechPreloadFile.delete()
    assertFalse(layout.speechEnginePresent())
    layout.speechPreloadFile.writeText("// preload")
    assertTrue(layout.speechEnginePresent())

    File(layout.speechDir, "sherpa-onnx/index.js").delete()
    assertFalse(layout.speechEnginePresent())
  }

  private fun createMinimalSpeechTree(layout: RuntimeLayout) {
    layout.ensureDir(File(layout.speechDir, "piper-phonemize"))
    layout.ensureDir(File(layout.speechDir, "sherpa-onnx"))
    File(layout.speechDir, "piper-phonemize/index.js").writeText("// piper")
    File(layout.speechDir, "sherpa-onnx/index.js").writeText("// sherpa")
    layout.speechMarker.writeText("marker")
    layout.speechPreloadFile.writeText("// preload")
  }
}
