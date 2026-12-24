package me.yoganata.pocketchamber.runtime

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import me.yoganata.pocketchamber.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RuntimeLayoutTest {
  @Test
  fun environmentForcesActualNpmAndHonorsOverrides() {
    val layout = RuntimeLayout(ApplicationProvider.getApplicationContext<Context>())
    val runtimeRequire = "--require=${layout.runtimePreloadFile.absolutePath}"
    val environment = layout.environment()
    assertEquals("npm", environment["OPENCHAMBER_PACKAGE_MANAGER"])
    assertEquals(layout.dataDir.absolutePath, environment["OPENCHAMBER_DATA_DIR"])
    assertEquals(layout.workspaceDir.absolutePath, environment["OPENCHAMBER_OPENCODE_CWD"])
    assertEquals(layout.opencodeBinary.absolutePath, environment["OPENCODE_BINARY"])
    assertEquals("mailto:pocketchamber@localhost", environment["OPENCHAMBER_VAPID_SUBJECT"])
    assertEquals(layout.certFile.absolutePath, environment["SSL_CERT_FILE"])
    assertEquals(layout.certDir.absolutePath, environment["SSL_CERT_DIR"])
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
  fun ensureBaseDirectoriesWritesRuntimePreloadScript() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val layout = RuntimeLayout(context)
    layout.ensureBaseDirectories()
    assertTrue(layout.runtimePreloadFile.isFile)
    val expected = context.resources.openRawResource(R.raw.runtime_preload).use { it.readBytes() }
    assertTrue(expected.isNotEmpty())
    assertTrue(expected.contentEquals(layout.runtimePreloadFile.readBytes()))

    layout.runtimePreloadFile.writeText("// stale preload")
    layout.ensureBaseDirectories()
    assertTrue(expected.contentEquals(layout.runtimePreloadFile.readBytes()))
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
