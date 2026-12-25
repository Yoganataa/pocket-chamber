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
class HostUpdateClientTest {
  private val keys = OpenChamberUpdateTestSupport.generateKeyPair()
  private val publicKeyPem = OpenChamberUpdateTestSupport.publicKeyPem(keys.public)

  private fun manifest(versionCode: Long, versionName: String = "0.3.$versionCode"): HostUpdateManifest {
    val json = OpenChamberUpdateTestSupport.hostManifestJson(
      versionCode = versionCode,
      versionName = versionName,
    )
    return HostUpdateManifestParser.parsePayload(json.toByteArray(Charsets.UTF_8))
  }

  private fun client(
    manifest: HostUpdateManifest,
    installed: InstalledHostVersion = InstalledHostVersion(3L, "0.3.0-phase3"),
    manifestFetcher: ((String, Int) -> String)? = null,
    manifestUrl: String = "https://example.com/host-update.json",
    key: String = publicKeyPem,
  ): HostUpdateClient =
    HostUpdateClient(
      manifestUrl = manifestUrl,
      publicKeyPem = key,
      installedVersion = { installed },
      manifestFetcher = manifestFetcher ?: { _, _ ->
        OpenChamberUpdateTestSupport.hostEnvelope(
          OpenChamberUpdateTestSupport.hostManifestJson(
            versionCode = manifest.versionCode,
            versionName = manifest.versionName,
          ),
          keys.private,
        )
      },
    )

  @Test
  fun reportsAvailableUpdateWhenManifestVersionCodeIsNewer() {
    val manifest = manifest(4L, "0.3.1")
    val result = runBlocking { client(manifest).check() }
    assertTrue(result is HostUpdateCheckResult.Available)
    val available = result as HostUpdateCheckResult.Available
    assertEquals(3L, available.installedVersionCode)
    assertEquals("0.3.0-phase3", available.installedVersionName)
    assertEquals(manifest, available.manifest)
  }

  @Test
  fun reportsUpToDateWhenManifestIsSameOrOlder() {
    for (latest in listOf(3L, 2L)) {
      val manifest = manifest(latest, "0.3.$latest")
      val result = runBlocking { client(manifest).check() }
      assertTrue(result is HostUpdateCheckResult.UpToDate)
      val upToDate = result as HostUpdateCheckResult.UpToDate
      assertEquals(3L, upToDate.installedVersionCode)
      assertEquals("0.3.0-phase3", upToDate.installedVersionName)
      assertEquals(latest, upToDate.latestVersionCode)
      assertEquals("0.3.$latest", upToDate.latestVersionName)
    }
  }

  @Test
  fun fetchesEnvelopeWithSharedSizeLimitAndRejectsTampering() {
    var requestedUrl = ""
    var requestedMax = 0
    val manifest = manifest(4L)
    val good = client(
      manifest = manifest,
      manifestFetcher = { url, maxBytes ->
        requestedUrl = url
        requestedMax = maxBytes
        OpenChamberUpdateTestSupport.hostEnvelope(privateKey = keys.private)
      },
    )
    val result = runBlocking { good.check() }
    assertTrue(result is HostUpdateCheckResult.Available)
    assertEquals("https://example.com/host-update.json", requestedUrl)
    assertEquals(SignedUpdateEnvelope.MAX_ENVELOPE_BYTES, requestedMax)

    val otherKey = OpenChamberUpdateTestSupport.generateKeyPair()
    val tampered = client(
      manifest = manifest,
      manifestFetcher = { _, _ ->
        OpenChamberUpdateTestSupport.hostEnvelope(
          OpenChamberUpdateTestSupport.hostManifestJson(versionCode = 4L),
          otherKey.private,
        )
      },
    )
    val failure = assertThrows(RuntimeFailure::class.java) { runBlocking { tampered.check() } }
    assertEquals("verify", failure.step)

    val wrongFormat = client(
      manifest = manifest,
      manifestFetcher = { _, _ ->
        OpenChamberUpdateTestSupport.envelope(
          OpenChamberUpdateTestSupport.hostManifestJson(versionCode = 4L),
          keys.private,
        )
      },
    )
    assertEquals(
      "verify",
      assertThrows(RuntimeFailure::class.java) { runBlocking { wrongFormat.check() } }.step,
    )
  }

  @Test
  fun requiresConfiguredManifestUrlAndSigningKey() {
    val manifest = manifest(4L)
    val noUrl = client(manifest = manifest, manifestUrl = "")
    assertEquals(
      "update",
      assertThrows(RuntimeFailure::class.java) { runBlocking { noUrl.fetchManifest() } }.step,
    )
    val noKey = client(manifest = manifest, key = "")
    assertEquals(
      "update",
      assertThrows(RuntimeFailure::class.java) { runBlocking { noKey.fetchManifest() } }.step,
    )
  }
}
