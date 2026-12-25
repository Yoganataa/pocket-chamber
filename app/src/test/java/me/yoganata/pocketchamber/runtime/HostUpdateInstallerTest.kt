package me.yoganata.pocketchamber.runtime

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class HostUpdateInstallerTest {
  @get:Rule
  val temp = TemporaryFolder()

  private lateinit var context: Context
  private val signer = setOf("a".repeat(64))
  private val manifest = OpenChamberUpdateTestSupport.hostManifest(versionCode = 4L, versionName = "0.3.1")

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
  }

  private fun metadata(
    packageName: String? = context.packageName,
    versionCode: Long = 4L,
    versionName: String? = "0.3.1",
    signerDigests: Set<String> = signer,
  ) = HostApkMetadata(packageName, versionCode, versionName, signerDigests)

  @Test
  fun acceptsMatchingNewerApkFromSamePackageAndSigner() {
    HostUpdateApkVerifier.verify(
      metadata = metadata(),
      manifest = manifest,
      installedPackageName = context.packageName,
      installedVersionCode = 3L,
      installedSignerDigests = signer,
    )
  }

  @Test
  fun rejectsInvalidOrUnsafeApkMetadata() {
    val failures = listOf(
      metadata(packageName = "com.example.other"),
      metadata(packageName = null),
      metadata(versionCode = 5L),
      metadata(versionCode = 3L),
      metadata(versionName = "0.3.2"),
      metadata(versionName = null),
      metadata(signerDigests = setOf("c".repeat(64))),
      metadata(signerDigests = emptySet()),
    )
    for (case in failures) {
      val failure = assertThrows(RuntimeFailure::class.java) {
        HostUpdateApkVerifier.verify(
          metadata = case,
          manifest = manifest,
          installedPackageName = context.packageName,
          installedVersionCode = 3L,
          installedSignerDigests = signer,
        )
      }
      assertEquals("verify", failure.step)
    }
    assertEquals(
      "verify",
      assertThrows(RuntimeFailure::class.java) {
        HostUpdateApkVerifier.verify(
          metadata = metadata(),
          manifest = manifest,
          installedPackageName = context.packageName,
          installedVersionCode = 4L,
          installedSignerDigests = signer,
        )
      }.step,
    )
    assertEquals(
      "verify",
      assertThrows(RuntimeFailure::class.java) {
        HostUpdateApkVerifier.verify(
          metadata = null,
          manifest = manifest,
          installedPackageName = context.packageName,
          installedVersionCode = 3L,
          installedSignerDigests = signer,
        )
      }.step,
    )
    assertEquals(
      "verify",
      assertThrows(RuntimeFailure::class.java) {
        HostUpdateApkVerifier.verify(
          metadata = metadata(),
          manifest = manifest,
          installedPackageName = context.packageName,
          installedVersionCode = 3L,
          installedSignerDigests = emptySet(),
        )
      }.step,
    )
  }

  @Test
  fun downloadsVerifiesAndCleansStaleApkFiles() {
    val updatesDir = File(temp.root, "updates").apply { assertTrue(mkdirs() || isDirectory) }
    val stale = File(updatesDir, "stale.apk").apply { writeText("old") }
    val partial = File(updatesDir, "host-update-4.apk.part").apply { writeText("part") }
    var progressDone = 0L
    var progressTotal = 0L
    var downloadCount = 0
    val installer = HostUpdateInstaller(
      context = context,
      availableBytes = { 1024L * 1024L * 1024L },
      apkMetadataReader = { metadata() },
      installedVersionCode = { 3L },
      installedSignerDigests = { signer },
      updatesDir = updatesDir,
      download = { _, destination, sha, size, onBytes ->
        downloadCount++
        assertEquals(manifest.artifact.sha256, sha)
        assertEquals(manifest.artifact.sizeBytes, size)
        destination.writeText("apk")
        onBytes(3L, 3L)
        onBytes(3L, 3L)
      },
    )
    val apk = runBlocking {
      installer.downloadAndVerify(manifest) { done, total ->
        progressDone = done
        progressTotal = total
      }
    }
    assertEquals(1, downloadCount)
    assertEquals(File(updatesDir, "host-update-4.apk"), apk)
    assertTrue(apk.isFile)
    assertFalse(stale.exists())
    assertTrue(partial.isFile)
    assertEquals(3L, progressDone)
    assertEquals(3L, progressTotal)
  }

  @Test
  fun rejectsInsufficientStorageBeforeDownloading() {
    val updatesDir = File(temp.root, "updates-low")
    var downloaded = false
    val installer = HostUpdateInstaller(
      context = context,
      availableBytes = { 1L },
      apkMetadataReader = { metadata() },
      installedVersionCode = { 3L },
      installedSignerDigests = { signer },
      updatesDir = updatesDir,
      download = { _, _, _, _, _ -> downloaded = true },
    )
    val failure = assertThrows(RuntimeFailure::class.java) {
      runBlocking { installer.downloadAndVerify(manifest) { _, _ -> } }
    }
    assertEquals("storage", failure.step)
    assertFalse(downloaded)
    assertFalse(updatesDir.exists())
  }

  @Test
  fun deletesDownloadedApkWhenMetadataVerificationFails() {
    val updatesDir = File(temp.root, "updates-bad")
    val installer = HostUpdateInstaller(
      context = context,
      availableBytes = { 1024L * 1024L * 1024L },
      apkMetadataReader = { metadata(signerDigests = setOf("wrong")) },
      installedVersionCode = { 3L },
      installedSignerDigests = { signer },
      updatesDir = updatesDir,
      download = { _, destination, _, _, onBytes ->
        destination.writeText("apk")
        onBytes(3L, 3L)
      },
    )
    val failure = assertThrows(RuntimeFailure::class.java) {
      runBlocking { installer.downloadAndVerify(manifest) { _, _ -> } }
    }
    assertEquals("verify", failure.step)
    assertTrue(failure.message.orEmpty().contains("signed"))
    assertFalse(File(updatesDir, "host-update-4.apk").exists())
    assertFalse(File(updatesDir, "host-update-4.apk.part").exists())
  }

  @Test
  fun deletesDownloadedApkWhenReaderThrows() {
    val updatesDir = File(temp.root, "updates-throw")
    val installer = HostUpdateInstaller(
      context = context,
      availableBytes = { 1024L * 1024L * 1024L },
      apkMetadataReader = { error("bad archive") },
      installedVersionCode = { 3L },
      installedSignerDigests = { signer },
      updatesDir = updatesDir,
      download = { _, destination, _, _, onBytes ->
        destination.writeText("apk")
        onBytes(3L, 3L)
      },
    )
    val failure = assertThrows(RuntimeFailure::class.java) {
      runBlocking { installer.downloadAndVerify(manifest) { _, _ -> } }
    }
    assertEquals("verify", failure.step)
    assertFalse(File(updatesDir, "host-update-4.apk").exists())
  }
}
