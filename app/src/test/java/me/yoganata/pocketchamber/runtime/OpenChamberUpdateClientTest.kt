package me.yoganata.pocketchamber.runtime

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OpenChamberUpdateClientTest {
  @get:Rule
  val temp = TemporaryFolder()

  private val keys = OpenChamberUpdateTestSupport.generateKeyPair()
  private val publicKeyPem = OpenChamberUpdateTestSupport.publicKeyPem(keys.public)
  private lateinit var layout: RuntimeLayout

  @Before
  fun setUp() {
    val filesRoot = File(temp.root, "files").apply { assertTrue(mkdirs() || isDirectory) }
    layout = RuntimeLayout(filesRoot)
    layout.ensureBaseDirectories()
  }

  private fun writeInstalledVersion(version: String) {
    OpenChamberUpdateTestSupport.writeOpenChamberTree(layout.appDir, version)
  }

  private fun envelopeFor(vararg entries: OpenChamberCatalogEntry): String =
    OpenChamberUpdateTestSupport.envelope(
      OpenChamberUpdateTestSupport.catalogPayload(
        *entries.map { entry ->
          OpenChamberUpdateTestSupport.entryJson(
            version = entry.version,
            minNodeVersion = entry.minNodeVersion,
            url = entry.artifact.url,
            sha256 = entry.artifact.sha256,
            sizeBytes = entry.artifact.sizeBytes,
            packageJson = entry.packageJson,
            changelog = entry.changelog,
            releaseUrl = entry.releaseUrl,
          )
        }.toTypedArray(),
      ),
      keys.private,
    )

  private fun client(
    vararg entries: OpenChamberCatalogEntry,
    node: String? = "24.24.0",
  ): OpenChamberUpdateClient =
    OpenChamberUpdateClient(
      layout = layout,
      manifestUrl = "https://example.com/openchamber-update.json",
      publicKeyPem = publicKeyPem,
      nodeVersion = { node?.let(SemanticVersion::parse) },
      manifestFetcher = { _, _ -> envelopeFor(*entries) },
    )

  @Test
  fun reportsAvailableUpdateWhenCompatible() {
    writeInstalledVersion("2.11.2")
    val entry = OpenChamberUpdateTestSupport.entry("2.12.0")
    val result = runBlocking { client(entry).check() }
    assertTrue(result is OpenChamberUpdateCheckResult.Available)
    val available = result as OpenChamberUpdateCheckResult.Available
    assertEquals("2.11.2", available.installedVersion)
    assertEquals("2.12.0", available.entry.version)
    assertNull(available.incompatibleReason)

    val status = runBlocking { client(entry).status() }
    assertEquals("2.11.2", status.installedVersion)
    assertEquals(SemanticVersion.parse("24.24.0"), status.nodeVersion)
    assertEquals(listOf("2.12.0"), status.entries.map { it.version })
    assertNull(status.compatibilityProblem(entry))
  }

  @Test
  fun reportsUpToDateWhenInstalledVersionIsEqualOrNewer() {
    val entry = OpenChamberUpdateTestSupport.entry("2.12.0")
    for (installed in listOf("2.12.0", "2.13.0")) {
      writeInstalledVersion(installed)
      val result = runBlocking { client(entry).check() }
      assertTrue(result is OpenChamberUpdateCheckResult.UpToDate)
      assertEquals(installed, result.installedVersion)
      assertEquals("2.12.0", (result as OpenChamberUpdateCheckResult.UpToDate).latestVersion)
    }
  }

  @Test
  fun reportsIncompatibleNodeVersionOnly() {
    writeInstalledVersion("2.11.2")
    val entry = OpenChamberUpdateTestSupport.entry("2.12.0", minNodeVersion = "24.30.0")
    val oldNode = runBlocking { client(entry, node = "24.4.0").check() } as OpenChamberUpdateCheckResult.Available
    assertNotNull(oldNode.incompatibleReason)
    assertTrue(oldNode.incompatibleReason!!.contains("Node.js"))
    assertFalse(oldNode.incompatibleReason!!.contains("OpenCode"))

    val unknownNode = runBlocking { client(entry, node = null).check() } as OpenChamberUpdateCheckResult.Available
    assertNotNull(unknownNode.incompatibleReason)
    assertTrue(unknownNode.incompatibleReason!!.contains("could not be determined"))

    val failure = assertThrows(RuntimeFailure::class.java) {
      runBlocking { client(entry, node = "24.4.0").requireCompatible(entry) }
    }
    assertEquals("update", failure.step)
  }

  @Test
  fun freshInstallPicksNewestCompatibleCatalogEntry() {
    val newest = OpenChamberUpdateTestSupport.entry("2.13.0", minNodeVersion = "25.0.0")
    val compatible = OpenChamberUpdateTestSupport.entry("2.12.0", minNodeVersion = "24.14.0")
    val older = OpenChamberUpdateTestSupport.entry("2.11.2")
    val chosen = runBlocking { client(newest, compatible, older).freshInstallEntry() }
    assertEquals("2.12.0", chosen?.version)

    val none = runBlocking { client(newest, node = "24.24.0").freshInstallEntry() }
    assertNull(none)
  }

  @Test
  fun cachesChangelogForOfflineReading() {
    writeInstalledVersion("2.11.2")
    val entry = OpenChamberUpdateTestSupport.entry("2.12.0", changelog = "## Changes\n- Faster")
    assertNull(client(entry).cachedChangelog("2.12.0"))

    runBlocking { client(entry).status() }
    val cached = client(entry).cachedChangelog("2.12.0")
    assertNotNull(cached)
    assertEquals("## Changes\n- Faster", cached!!.changelog)
    assertEquals(entry.releaseUrl, cached.releaseUrl)

    File(layout.catalogCacheDir, "2.12.0.json").writeText("not json")
    assertNull(client(entry).cachedChangelog("2.12.0"))
  }

  @Test
  fun reportsMissingInstallAndRejectsTamperedCatalog() {
    val entry = OpenChamberUpdateTestSupport.entry("2.12.0")
    val missing = assertThrows(RuntimeFailure::class.java) {
      runBlocking { client(entry).check() }
    }
    assertEquals("update", missing.step)

    writeInstalledVersion("2.11.2")
    val otherKey = OpenChamberUpdateTestSupport.generateKeyPair()
    val otherEnvelope = OpenChamberUpdateTestSupport.envelope(
      OpenChamberUpdateTestSupport.catalogPayload(OpenChamberUpdateTestSupport.entryJson("2.12.0")),
      otherKey.private,
    )
    val tamperedClient = OpenChamberUpdateClient(
      layout = layout,
      manifestUrl = "https://example.com/openchamber-update.json",
      publicKeyPem = publicKeyPem,
      manifestFetcher = { _, _ -> otherEnvelope },
    )
    val failure = assertThrows(RuntimeFailure::class.java) {
      runBlocking { tamperedClient.check() }
    }
    assertEquals("verify", failure.step)
  }

  @Test
  fun readsInstalledVersionAndRequiresConfiguredManifestAndKey() {
    val entry = OpenChamberUpdateTestSupport.entry("2.12.0")
    assertNull(client(entry).installedVersion())
    writeInstalledVersion("2.11.2")
    assertEquals("2.11.2", client(entry).installedVersion())

    val noUrl = OpenChamberUpdateClient(layout = layout, manifestUrl = "", publicKeyPem = publicKeyPem)
    assertEquals("update", assertThrows(RuntimeFailure::class.java) { runBlocking { noUrl.fetchCatalog() } }.step)
    val noKey = OpenChamberUpdateClient(layout = layout, manifestUrl = "https://example.com/manifest.json", publicKeyPem = "")
    assertEquals("update", assertThrows(RuntimeFailure::class.java) { runBlocking { noKey.fetchCatalog() } }.step)
  }
}
