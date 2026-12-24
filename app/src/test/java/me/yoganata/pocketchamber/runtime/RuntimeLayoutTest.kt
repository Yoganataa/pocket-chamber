package me.yoganata.pocketchamber.runtime

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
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
    val environment = layout.environment()
    assertEquals("npm", environment["OPENCHAMBER_PACKAGE_MANAGER"])
    assertEquals(layout.dataDir.absolutePath, environment["OPENCHAMBER_DATA_DIR"])
    assertEquals(layout.workspaceDir.absolutePath, environment["OPENCHAMBER_OPENCODE_CWD"])
    assertEquals(layout.opencodeBinary.absolutePath, environment["OPENCODE_BINARY"])
    assertEquals(layout.certFile.absolutePath, environment["SSL_CERT_FILE"])
    assertFalse(environment["PATH"].isNullOrBlank())

    val overridden = layout.environment(mapOf("OPENCHAMBER_PACKAGE_MANAGER" to "npm-test"))
    assertEquals("npm-test", overridden["OPENCHAMBER_PACKAGE_MANAGER"])
  }

  @Test
  fun environmentOmitsSpeechPreloadWhenEngineIsMissing() {
    val layout = RuntimeLayout(ApplicationProvider.getApplicationContext<Context>())
    assertFalse(layout.speechEnginePresent())
    val environment = layout.environment()
    assertFalse(environment.containsKey("NODE_OPTIONS"))
    assertFalse(environment.containsKey("SPEECH_ENGINE_DIR"))
  }

  @Test
  fun environmentInjectsSpeechPreloadWhenEngineIsPresent() {
    val layout = RuntimeLayout(ApplicationProvider.getApplicationContext<Context>())
    createMinimalSpeechTree(layout)
    assertTrue(layout.speechEnginePresent())

    val environment = layout.environment()
    assertEquals(layout.speechDir.absolutePath, environment["SPEECH_ENGINE_DIR"])
    assertEquals(
      "--require=${layout.speechPreloadFile.absolutePath}",
      environment["NODE_OPTIONS"],
    )
  }

  @Test
  fun environmentPreservesExistingNodeOptionsAndHonorsSpeechOverride() {
    val layout = RuntimeLayout(ApplicationProvider.getApplicationContext<Context>())
    createMinimalSpeechTree(layout)
    val requireFlag = "--require=${layout.speechPreloadFile.absolutePath}"

    val existing = layout.environment(mapOf("NODE_OPTIONS" to "--trace-warnings"))
    assertEquals("$requireFlag --trace-warnings", existing["NODE_OPTIONS"])

    val alreadyPresent = layout.environment(mapOf("NODE_OPTIONS" to "--trace-warnings $requireFlag"))
    assertEquals("--trace-warnings $requireFlag", alreadyPresent["NODE_OPTIONS"])

    val overridden = layout.environment(mapOf("SPEECH_ENGINE_DIR" to "/custom/speech"))
    assertEquals("/custom/speech", overridden["SPEECH_ENGINE_DIR"])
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
