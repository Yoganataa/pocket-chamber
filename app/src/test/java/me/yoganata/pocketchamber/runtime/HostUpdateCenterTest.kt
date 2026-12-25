package me.yoganata.pocketchamber.runtime

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HostUpdateCenterTest {
  private val keys = OpenChamberUpdateTestSupport.generateKeyPair()
  private val publicKeyPem = OpenChamberUpdateTestSupport.publicKeyPem(keys.public)
  private var clockMs = 1_000_000L
  private var fetchCount = 0
  private var failFetch = false
  private var installed = InstalledHostVersion(3L, "0.3.0-phase3")

  private fun center(versionCode: Long = 4L, versionName: String = "0.3.1"): HostUpdateCenter {
    val client = HostUpdateClient(
      manifestUrl = "https://example.com/host-update.json",
      publicKeyPem = publicKeyPem,
      installedVersion = { installed },
      manifestFetcher = { _, _ ->
        fetchCount++
        if (failFetch) throw RuntimeFailure("download", "manifest offline")
        OpenChamberUpdateTestSupport.hostEnvelope(
          OpenChamberUpdateTestSupport.hostManifestJson(
            versionCode = versionCode,
            versionName = versionName,
          ),
          keys.private,
        )
      },
    )
    return HostUpdateCenter(client) { clockMs }
  }

  @Test
  fun cachesManifestForFiveMinutesAndReevaluatesInstalledVersion() {
    val center = center()
    val first = runBlocking { center.check() }
    assertTrue(first is HostUpdateCheckResult.Available)
    assertEquals(1, fetchCount)

    installed = InstalledHostVersion(4L, "0.3.1")
    val second = runBlocking { center.check() }
    assertTrue(second is HostUpdateCheckResult.UpToDate)
    assertEquals(1, fetchCount)
    assertEquals(4L, second.installedVersionCode)

    clockMs += 4L * 60L * 1000L + 59L * 1000L
    runBlocking { center.check() }
    assertEquals(1, fetchCount)

    clockMs += 2L * 1000L
    runBlocking { center.check() }
    assertEquals(2, fetchCount)

    runBlocking { center.check(force = true) }
    assertEquals(3, fetchCount)
  }

  @Test
  fun doesNotCacheErrorsAndKeepsLastGoodManifest() {
    val center = center()
    failFetch = true
    var failure = assertThrows(RuntimeFailure::class.java) { runBlocking { center.check() } }
    assertEquals("download", failure.step)
    assertEquals(1, fetchCount)
    failure = assertThrows(RuntimeFailure::class.java) { runBlocking { center.check() } }
    assertEquals("download", failure.step)
    assertEquals(2, fetchCount)

    failFetch = false
    val good = runBlocking { center.check() }
    assertTrue(good is HostUpdateCheckResult.Available)
    assertEquals(3, fetchCount)

    failFetch = true
    assertThrows(RuntimeFailure::class.java) { runBlocking { center.check(force = true) } }
    assertEquals(4, fetchCount)
    val stillCached = runBlocking { center.check() }
    assertTrue(stillCached is HostUpdateCheckResult.Available)
    assertEquals(4, fetchCount)

    center.invalidate()
    failure = assertThrows(RuntimeFailure::class.java) { runBlocking { center.check() } }
    assertEquals("download", failure.step)
    assertEquals(5, fetchCount)
  }
}
