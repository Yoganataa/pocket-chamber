package me.yoganata.pocketchamber.runtime

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RuntimeVersionProbeTest {
  @get:Rule
  val temp = TemporaryFolder()

  private fun layoutWithManifest(contents: String?): RuntimeLayout {
    val filesRoot = File(temp.root, "files").apply { assertTrue(mkdirs() || isDirectory) }
    val layout = RuntimeLayout(filesRoot)
    if (contents != null) {
      val serverDir = File(layout.appDir, "node_modules/@openchamber/web/build/opencode-server")
      assertTrue(serverDir.mkdirs() || serverDir.isDirectory)
      File(serverDir, "serve.mjs").writeText("// serve")
      val manifest = File(serverDir, "assets/manifest.json")
      assertTrue(manifest.parentFile!!.mkdirs() || manifest.parentFile!!.isDirectory)
      manifest.writeText(contents)
    }
    return layout
  }

  @Test
  fun readsBundledOpenCodeVersionFromManifest() {
    val layout = layoutWithManifest("""{"version":"2.6.6","mode":"node_modules"}""")
    assertEquals("2.6.6", readBundledOpenCodeVersion(layout))
    assertEquals(SemanticVersion.parse("2.6.6"), RuntimeVersionProbe(layout).openCodeVersion())
  }

  @Test
  fun ignoresMissingOrInvalidBundledOpenCodeManifest() {
    assertNull(readBundledOpenCodeVersion(layoutWithManifest(null)))
    assertEquals(null, RuntimeVersionProbe(layoutWithManifest(null)).openCodeVersion())
    assertNull(readBundledOpenCodeVersion(layoutWithManifest("not json")))
    assertNull(readBundledOpenCodeVersion(layoutWithManifest("""{"version":""}""")))
    assertNull(RuntimeVersionProbe(layoutWithManifest("""{"version":"latest"}""")).openCodeVersion())
  }
}
