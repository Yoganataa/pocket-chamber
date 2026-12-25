package me.yoganata.pocketchamber.runtime

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
class OpenChamberUpdateCenterTest {
  @get:Rule
  val temp = TemporaryFolder()

  private val keys = OpenChamberUpdateTestSupport.generateKeyPair()
  private val publicKeyPem = OpenChamberUpdateTestSupport.publicKeyPem(keys.public)
  private lateinit var layout: RuntimeLayout
  private var clockMs = 1_000_000L
  private var fetchCount = 0
  private var failFetch = false

  @Before
  fun setUp() {
    val filesRoot = File(temp.root, "files").apply { assertTrue(mkdirs() || isDirectory) }
    layout = RuntimeLayout(filesRoot)
    layout.ensureBaseDirectories()
  }

  private fun writeInstalled(version: String) {
    OpenChamberUpdateTestSupport.writeOpenChamberTree(layout.appDir, version)
  }

  private fun center(vararg entries: OpenChamberCatalogEntry): OpenChamberUpdateCenter {
    val payload = OpenChamberUpdateTestSupport.catalogPayload(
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
    )
    val client = OpenChamberUpdateClient(
      layout = layout,
      manifestUrl = "https://example.com/openchamber-update.json",
      publicKeyPem = publicKeyPem,
      nodeVersion = { SemanticVersion.parse("24.24.0") },
      manifestFetcher = { _, _ ->
        fetchCount++
        if (failFetch) throw RuntimeFailure("download", "catalog offline")
        OpenChamberUpdateTestSupport.envelope(payload, keys.private)
      },
    )
    return OpenChamberUpdateCenter(client) { clockMs }
  }

  @Test
  fun sharesCachedCatalogForFiveMinutesAndRefreshesInstalledVersion() {
    writeInstalled("2.11.2")
    val center = center(OpenChamberUpdateTestSupport.entry("2.12.0"))

    val first = runBlocking { center.status() }
    assertEquals(1, fetchCount)
    assertEquals("2.11.2", first.installedVersion)
    assertNotNull(center.cachedStatus())

    clockMs += 4L * 60L * 1000L
    writeInstalled("2.12.0")
    val second = runBlocking { center.status() }
    assertEquals(1, fetchCount)
    assertEquals("2.12.0", second.installedVersion)
    assertEquals("2.12.0", center.cachedStatus()!!.installedVersion)

    clockMs += 60L * 1000L + 1L
    val third = runBlocking { center.status() }
    assertEquals(2, fetchCount)
    assertEquals("2.12.0", third.installedVersion)

    runBlocking { center.status(force = true) }
    assertEquals(3, fetchCount)
  }

  @Test
  fun doesNotCacheErrorsAndKeepsLastGoodCatalog() {
    writeInstalled("2.11.2")
    val center = center(OpenChamberUpdateTestSupport.entry("2.12.0"))

    failFetch = true
    var failure = assertThrows(RuntimeFailure::class.java) { runBlocking { center.status() } }
    assertEquals("download", failure.step)
    assertEquals(1, fetchCount)
    assertNull(center.cachedStatus())

    failure = assertThrows(RuntimeFailure::class.java) { runBlocking { center.status() } }
    assertEquals("download", failure.step)
    assertEquals(2, fetchCount)

    failFetch = false
    val good = runBlocking { center.status() }
    assertEquals(3, fetchCount)
    assertEquals(listOf("2.12.0"), good.entries.map { it.version })

    failFetch = true
    assertThrows(RuntimeFailure::class.java) { runBlocking { center.status(force = true) } }
    assertEquals(4, fetchCount)
    val stillCached = runBlocking { center.status() }
    assertEquals(4, fetchCount)
    assertEquals("2.12.0", stillCached.entries.single().version)
  }

  @Test
  fun checkUsesFreshInstalledVersionWithCachedCatalog() {
    writeInstalled("2.11.2")
    val center = center(OpenChamberUpdateTestSupport.entry("2.12.0"))

    val available = runBlocking { center.check() }
    assertTrue(available is OpenChamberUpdateCheckResult.Available)
    assertEquals("2.11.2", available.installedVersion)
    assertEquals(1, fetchCount)

    writeInstalled("2.12.0")
    val upToDate = runBlocking { center.check() }
    assertTrue(upToDate is OpenChamberUpdateCheckResult.UpToDate)
    assertEquals("2.12.0", upToDate.installedVersion)
    assertEquals(1, fetchCount)
  }

  @Test
  fun invalidateForcesCatalogRefresh() {
    writeInstalled("2.11.2")
    val center = center(OpenChamberUpdateTestSupport.entry("2.12.0"))
    runBlocking { center.status() }
    assertEquals(1, fetchCount)
    assertNotNull(center.cachedStatus())

    center.invalidate()
    assertNull(center.cachedStatus())
    runBlocking { center.status() }
    assertEquals(2, fetchCount)
  }
}
