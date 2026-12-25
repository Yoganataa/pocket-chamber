package me.yoganata.pocketchamber.runtime

import android.content.Context
import androidx.test.core.app.ApplicationProvider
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
import org.json.JSONObject

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OpenChamberUpdateInstallerTest {
  @get:Rule
  val temp = TemporaryFolder()

  private lateinit var layout: RuntimeLayout
  private lateinit var installer: RuntimeInstaller
  private val oldLockSha = "1".repeat(64)

  @Before
  fun setUp() {
    val filesRoot = File(temp.root, "files").apply { assertTrue(mkdirs() || isDirectory) }
    layout = RuntimeLayout(filesRoot)
    layout.ensureBaseDirectories()
    installer = RuntimeInstaller(
      context = ApplicationProvider.getApplicationContext<Context>(),
      layout = layout,
      downloader = HttpDownloader(),
      customExtractor = object : RuntimeBundleExtractor(JvmFileSystemOps()) {},
      availableBytes = { 1024L * 1024L * 1024L },
    )
  }

  private fun seedLegacy(version: String = "2.11.2") {
    layout.termuxMarker.writeText("termux-test")
    layout.openChamberMarker.writeText(oldLockSha)
    OpenChamberUpdateTestSupport.writeOpenChamberTree(layout.appDir, version, extraMarker = "old")
  }

  private fun packageCommand(version: String): suspend (CommandSpec) -> Int = { spec ->
    assertEquals("npm ci", spec.label.substringBefore(" --"))
    assertTrue(spec.label.contains("--allow-remote=root"))
    assertTrue(spec.label.contains("--os=android"))
    assertTrue(spec.label.contains("--cpu=arm64"))
    assertTrue(spec.label.contains("--ignore-scripts"))
    assertTrue(spec.label.contains("--omit=dev"))
    OpenChamberUpdateTestSupport.writeOpenChamberTree(spec.workingDir, version, extraMarker = "new")
    val shadow = File(spec.workingDir, "node_modules/@openchamber/web/node_modules/node-pty")
    assertTrue(shadow.mkdirs() || shadow.isDirectory)
    File(shadow, "package.json").writeText("""{"name":"node-pty"}""")
    0
  }

  private fun cacheEntry(version: String = "2.12.0"): OpenChamberCatalogEntry {
    val lockBytes = OpenChamberUpdateTestSupport.lockfile(version)
    assertTrue(layout.updateCacheDir.isDirectory)
    layout.updateLockFile.writeBytes(lockBytes)
    return OpenChamberUpdateTestSupport.entry(
      version = version,
      lockfile = lockBytes,
      changelog = "Changes for $version",
    )
  }

  private suspend fun installCatalogPending(entry: OpenChamberCatalogEntry): PendingOpenChamberVersionTransaction? =
    installer.installCatalogOpenChamber(
      entry = entry,
      runCommand = packageCommand(entry.version),
      onDownloadProgress = { _, _ -> },
      onLog = {},
    )

  private fun slot(version: String): File = File(layout.openChamberVersionsDir, version)

  @Test
  fun installsBundledOpenChamberAsFreshActiveVersion() {
    val lockSha = runBlocking { installer.bundledLockSha256() }
    val version = runBlocking { installer.bundledOpenChamberVersion() }
    assertNotNull(version)
    val target = version!!
    val record = runBlocking {
      installer.installBundledOpenChamber(
        lockSha256 = lockSha,
        version = target,
        runCommand = packageCommand(target),
        onLog = {},
      )
    }
    assertEquals(target, record.version)
    assertTrue(record.bundled)
    assertTrue(OpenChamberTree.isValid(layout.appDir))
    assertEquals(lockSha, layout.openChamberMarker.readText())
    assertFalse(layout.versionTransactionMarker.exists())
    val state = installer.versionState()
    assertNotNull(state)
    assertEquals(target, state!!.activeVersion)
    assertNull(state.previousVersion)
    assertEquals(listOf(target), state.versions.map { it.version })
    assertTrue(File(layout.appDir, "tree-new.txt").isFile)
    assertFalse(File(layout.appDir, "node_modules/@openchamber/web/node_modules/node-pty").exists())
  }

  @Test
  fun freshCatalogInstallCommitsWithoutPendingTransaction() {
    val entry = cacheEntry("2.12.0")
    val pending = runBlocking { installCatalogPending(entry) }
    assertNull(pending)
    assertFalse(layout.versionTransactionMarker.exists())
    val state = installer.versionState()
    assertEquals("2.12.0", state!!.activeVersion)
    assertNull(state.previousVersion)
    assertEquals(1, state.versions.size)
    val record = state.active()
    assertEquals(entry.artifact.sha256, record.lockSha256)
    assertEquals(entry.changelog, record.changelog)
    assertEquals(entry.releaseUrl, record.releaseUrl)
    assertFalse(record.bundled)
    assertEquals(entry.artifact.sha256, layout.openChamberMarker.readText())
    assertTrue(OpenChamberTree.isValid(layout.appDir))
  }

  @Test
  fun installsCatalogUpdateAsPendingTransactionAndFinalizesAfterHealth() {
    seedLegacy()
    val entry = cacheEntry("2.12.0")
    val pending = runBlocking { installCatalogPending(entry) }
    assertNotNull(pending)
    assertEquals("install", pending!!.operation)
    assertEquals("update", pending.label)
    assertEquals("2.11.2", pending.fromVersion)
    assertEquals("2.12.0", pending.toVersion)
    assertEquals(pending, installer.pendingVersionTransaction())
    assertEquals("2.12.0", installer.installedOpenChamberVersion())
    assertEquals("2.12.0", OpenChamberUpdateTestSupport.readPackageVersion(layout.appDir))
    assertTrue(File(layout.appDir, "tree-new.txt").isFile)
    assertFalse(File(layout.appDir, "tree-old.txt").exists())
    assertFalse(File(layout.appDir, "node_modules/@openchamber/web/node_modules/node-pty").exists())
    assertTrue(OpenChamberTree.isValid(slot("2.11.2")))
    assertTrue(File(slot("2.11.2"), "tree-old.txt").isFile)
    assertEquals(entry.artifact.sha256, layout.openChamberMarker.readText())
    assertFalse(layout.updateMarker.exists())
    assertTrue(layout.versionTransactionMarker.isFile)
    val state = installer.versionState()
    assertEquals("2.12.0", state!!.activeVersion)
    assertEquals("2.11.2", state.previousVersion)
    assertEquals(setOf("2.12.0", "2.11.2"), state.versions.map { it.version }.toSet())

    installer.finalizePendingVersionTransaction()
    assertNull(installer.pendingVersionTransaction())
    assertFalse(layout.versionTransactionMarker.exists())
    assertEquals("2.12.0", installer.installedOpenChamberVersion())
    assertTrue(OpenChamberTree.isValid(slot("2.11.2")))
    assertFalse(slot("2.12.0").exists())
    assertEquals(0, layout.updateCacheDir.listFiles().orEmpty().size)
  }

  @Test
  fun rollsBackPendingCatalogUpdateAndRestoresOldVersion() {
    seedLegacy()
    val entry = cacheEntry("2.12.0")
    val pending = runBlocking { installCatalogPending(entry) }
    assertNotNull(pending)

    installer.rollbackPendingVersionTransaction()

    assertNull(installer.pendingVersionTransaction())
    assertFalse(layout.versionTransactionMarker.exists())
    assertEquals("2.11.2", OpenChamberUpdateTestSupport.readPackageVersion(layout.appDir))
    assertTrue(File(layout.appDir, "tree-old.txt").isFile)
    assertFalse(File(layout.appDir, "tree-new.txt").exists())
    assertEquals(oldLockSha, layout.openChamberMarker.readText())
    assertFalse(layout.updateMarker.exists())
    assertEquals("termux-test", layout.termuxMarker.readText())
    val state = installer.versionState()
    assertEquals("2.11.2", state!!.activeVersion)
    assertNull(state.previousVersion)
    assertEquals(listOf("2.11.2"), state.versions.map { it.version })
    assertFalse(slot("2.12.0").exists())
    assertEquals(0, layout.updateCacheDir.listFiles().orEmpty().size)
  }

  @Test
  fun recoversInterruptedPendingTransactionOnStartup() {
    seedLegacy()
    val entry = cacheEntry("2.12.0")
    assertNotNull(runBlocking { installCatalogPending(entry) })
    assertEquals("2.12.0", installer.installedOpenChamberVersion())

    installer.recoverInterruptedVersionTransaction()

    assertNull(installer.pendingVersionTransaction())
    assertFalse(layout.versionTransactionMarker.exists())
    assertEquals("2.11.2", installer.installedOpenChamberVersion())
    assertTrue(File(layout.appDir, "tree-old.txt").isFile)
    assertEquals(oldLockSha, layout.openChamberMarker.readText())
    assertTrue(installer.versionState()!!.versions.map { it.version } == listOf("2.11.2"))
  }

  @Test
  fun rejectsSecondVersionOperationWhileOneIsPending() {
    seedLegacy()
    val entry = cacheEntry("2.12.0")
    assertNotNull(runBlocking { installCatalogPending(entry) })
    val failure = assertThrows(RuntimeFailure::class.java) {
      runBlocking { installCatalogPending(entry) }
    }
    assertEquals("update", failure.step)
    assertTrue(failure.message.orEmpty().contains("pending"))
  }

  @Test
  fun rejectsCatalogTreeMissingAdapterBeforeCommit() {
    seedLegacy()
    val entry = cacheEntry("2.12.0")
    val missingAdapter = { spec: CommandSpec ->
      OpenChamberUpdateTestSupport.writeOpenChamberTree(spec.workingDir, "2.12.0")
      // Helper writes the adapter as a file; replacing it with a missing path triggers validation.
      File(spec.workingDir, "node_modules/@opencode/pty-android-arm64/bin/opencode-pty").delete()
      0
    }
    val failure = assertThrows(RuntimeFailure::class.java) {
      runBlocking {
        installer.installCatalogOpenChamber(entry, missingAdapter, { _, _ -> }, {})
      }
    }
    assertEquals("verify", failure.step)
    assertTrue(failure.message.orEmpty().contains("opencode-pty"))
    assertNull(installer.pendingVersionTransaction())
    assertEquals("2.11.2", OpenChamberUpdateTestSupport.readPackageVersion(layout.appDir))
    assertTrue(File(layout.appDir, "tree-old.txt").isFile)
    assertEquals(oldLockSha, layout.openChamberMarker.readText())
    assertFalse(layout.appStagingDir.exists())
    assertFalse(layout.versionTransactionMarker.exists())
  }

  @Test
  fun rejectsLockfileForAnotherVersionBeforeRunningNpm() {
    seedLegacy()
    val badLock = OpenChamberUpdateTestSupport.lockfile("2.11.2")
    layout.updateLockFile.writeBytes(badLock)
    val badEntry = OpenChamberUpdateTestSupport.entry("2.12.0", lockfile = badLock)
    val failure = assertThrows(RuntimeFailure::class.java) {
      runBlocking {
        installer.installCatalogOpenChamber(
          entry = badEntry,
          runCommand = { error("npm ci must not run for an invalid lockfile") },
          onDownloadProgress = { _, _ -> },
          onLog = {},
        )
      }
    }
    assertEquals("verify", failure.step)
    assertNull(installer.pendingVersionTransaction())
    assertEquals("2.11.2", OpenChamberUpdateTestSupport.readPackageVersion(layout.appDir))
    assertTrue(File(layout.appDir, "tree-old.txt").isFile)
    assertEquals(oldLockSha, layout.openChamberMarker.readText())
    assertFalse(layout.appStagingDir.exists())
  }

  @Test
  fun switchesBetweenInstalledVersionsAndRollsBack() {
    seedLegacy()
    val entry = cacheEntry("2.12.0")
    assertNotNull(runBlocking { installCatalogPending(entry) })
    installer.finalizePendingVersionTransaction()
    assertEquals("2.12.0", installer.installedOpenChamberVersion())

    val rollback = installer.switchOpenChamber("2.11.2", rollback = true)
    assertEquals("rollback", rollback.operation)
    assertEquals("rollback", rollback.label)
    assertEquals("2.12.0", rollback.fromVersion)
    assertEquals("2.11.2", rollback.toVersion)
    assertEquals("2.11.2", installer.installedOpenChamberVersion())
    assertTrue(File(layout.appDir, "tree-old.txt").isFile)
    assertTrue(OpenChamberTree.isValid(slot("2.12.0")))
    assertEquals(oldLockSha, layout.openChamberMarker.readText())
    var state = installer.versionState()!!
    assertEquals("2.11.2", state.activeVersion)
    assertEquals("2.12.0", state.previousVersion)
    assertTrue(state.find("2.11.2")!!.bundled)
    assertFalse(state.find("2.12.0")!!.bundled)
    installer.finalizePendingVersionTransaction()
    assertNull(installer.pendingVersionTransaction())
    assertTrue(OpenChamberTree.isValid(slot("2.12.0")))
    assertFalse(slot("2.11.2").exists())

    val forward = installer.switchOpenChamber("2.12.0")
    assertEquals("switch", forward.operation)
    assertEquals("2.12.0", installer.installedOpenChamberVersion())
    assertTrue(File(layout.appDir, "tree-new.txt").isFile)
    installer.finalizePendingVersionTransaction()
    state = installer.versionState()!!
    assertEquals("2.12.0", state.activeVersion)
    assertEquals("2.11.2", state.previousVersion)
    assertEquals(2, state.versions.size)

    val invalid = assertThrows(RuntimeFailure::class.java) {
      installer.switchOpenChamber("2.9.0")
    }
    assertEquals("version", invalid.step)
    val same = assertThrows(RuntimeFailure::class.java) {
      installer.switchOpenChamber("2.12.0")
    }
    assertEquals("version", same.step)
  }

  @Test
  fun installingCatalogVersionThatIsAlreadyStoredSwitchesWithoutDownloading() {
    seedLegacy()
    val entry = cacheEntry("2.12.0")
    assertNotNull(runBlocking { installCatalogPending(entry) })
    installer.finalizePendingVersionTransaction()
    assertTrue(OpenChamberTree.isValid(slot("2.11.2")))
    assertFalse(layout.updateLockFile.exists())

    val older = OpenChamberUpdateTestSupport.entry(
      "2.11.2",
      changelog = "Updated old changelog",
      releaseUrl = "https://example.com/releases/2.11.2",
    )
    val pending = runBlocking {
      installer.installCatalogOpenChamber(
        entry = older,
        runCommand = { error("npm ci must not run for an already installed slot") },
        onDownloadProgress = { _, _ -> },
        onLog = {},
      )
    }
    assertEquals("switch", pending!!.operation)
    assertEquals("2.11.2", installer.installedOpenChamberVersion())
    installer.finalizePendingVersionTransaction()
    val record = installer.versionState()!!.find("2.11.2")!!
    assertEquals("Updated old changelog", record.changelog)
    assertEquals("https://example.com/releases/2.11.2", record.releaseUrl)
  }

  @Test
  fun deletesInactiveVersionButRefusesActiveVersion() {
    seedLegacy()
    val entry = cacheEntry("2.12.0")
    assertNotNull(runBlocking { installCatalogPending(entry) })
    installer.finalizePendingVersionTransaction()
    assertEquals("2.12.0", installer.installedOpenChamberVersion())
    assertTrue(slot("2.11.2").isDirectory)

    val afterDelete = installer.deleteInstalledVersion("2.11.2")
    assertEquals("2.12.0", afterDelete.activeVersion)
    assertNull(afterDelete.previousVersion)
    assertEquals(listOf("2.12.0"), afterDelete.versions.map { it.version })
    assertFalse(slot("2.11.2").exists())
    assertTrue(OpenChamberTree.isValid(layout.appDir))
    assertEquals("2.12.0", installer.installedOpenChamberVersion())

    val activeFailure = assertThrows(RuntimeFailure::class.java) {
      installer.deleteInstalledVersion("2.12.0")
    }
    assertEquals("version", activeFailure.step)
    val missingFailure = assertThrows(RuntimeFailure::class.java) {
      installer.deleteInstalledVersion("2.11.2")
    }
    assertEquals("version", missingFailure.step)
  }

  @Test
  fun migratesLegacyUpdateMarkerIntoTypedVersionStore() {
    seedLegacy("2.11.2")
    OpenChamberUpdateTestSupport.writeOpenChamberTree(layout.appDir, "2.11.2", extraMarker = "old")
    val legacySha = OpenChamberUpdateTestSupport.sha256(OpenChamberUpdateTestSupport.lockfile("2.11.2"))
    layout.updateMarker.writeText(
      JSONObject().apply {
        put("version", "2.11.2")
        put("kind", "packages")
        put("lockSha256", legacySha)
      }.toString(),
    )
    layout.openChamberMarker.writeText(oldLockSha)

    val state = installer.versionState()
    assertNotNull(state)
    assertEquals("2.11.2", state!!.activeVersion)
    assertEquals(legacySha, state.active().lockSha256)
    assertEquals(layout.updateMarker.exists(), false)
    assertEquals(layout.openChamberMarker.readText(), oldLockSha)
  }

  @Test
  fun prunesOldestVersionWhenNewCatalogVersionFinalizesAndKeepsItForRollback() {
    seedLegacy("2.11.2")
    assertNotNull(runBlocking { installCatalogPending(cacheEntry("2.12.0")) })
    installer.finalizePendingVersionTransaction()
    assertTrue(OpenChamberTree.isValid(slot("2.11.2")))

    assertNotNull(runBlocking { installCatalogPending(cacheEntry("2.13.0")) })
    assertTrue(slot("2.11.2").isDirectory)
    installer.rollbackPendingVersionTransaction()
    var state = installer.versionState()!!
    assertEquals("2.12.0", state.activeVersion)
    assertEquals("2.11.2", state.previousVersion)
    assertEquals(setOf("2.11.2", "2.12.0"), state.versions.map { it.version }.toSet())
    assertTrue(OpenChamberTree.isValid(slot("2.11.2")))
    assertFalse(slot("2.13.0").exists())

    assertNotNull(runBlocking { installCatalogPending(cacheEntry("2.13.0")) })
    installer.finalizePendingVersionTransaction()
    state = installer.versionState()!!
    assertEquals("2.13.0", state.activeVersion)
    assertEquals("2.12.0", state.previousVersion)
    assertEquals(setOf("2.12.0", "2.13.0"), state.versions.map { it.version }.toSet())
    assertFalse(slot("2.11.2").exists())
    assertTrue(OpenChamberTree.isValid(slot("2.12.0")))
  }

  @Test
  fun defersBootstrapUntilLegacyPendingUpdateRecoveryCompletes() {
    seedLegacy("2.11.2")
    layout.nodeBinary.parentFile?.mkdirs()
    layout.nodeBinary.writeText("node")
    assertTrue(layout.appDir.renameTo(layout.appBackupDir))
    OpenChamberUpdateTestSupport.writeOpenChamberTree(layout.appDir, "2.12.0", extraMarker = "new")
    layout.openChamberMarker.writeText("c".repeat(64))
    layout.updatePendingMarker.writeText(
      JSONObject().apply {
        put(
          "markers",
          JSONObject().apply {
            put(layout.openChamberMarker.name, oldLockSha)
            put(layout.termuxMarker.name, "termux-test")
          },
        )
      }.toString(),
    )

    assertTrue(installer.isRuntimePresentQuick())
    assertNull(installer.versionState())
    assertFalse(layout.versionStoreMarker.exists())
    assertTrue(layout.updatePendingMarker.isFile)
    assertTrue(layout.versionTransactionMarker.exists() == false)

    installer.recoverInterruptedVersionTransaction()
    assertFalse(layout.updatePendingMarker.exists())
    assertEquals("2.11.2", OpenChamberUpdateTestSupport.readPackageVersion(layout.appDir))
    assertTrue(File(layout.appDir, "tree-old.txt").isFile)
    assertFalse(File(layout.appDir, "tree-new.txt").exists())
    assertEquals(oldLockSha, layout.openChamberMarker.readText())
    val state = installer.versionState()
    assertNotNull(state)
    assertEquals("2.11.2", state!!.activeVersion)
    assertEquals(oldLockSha, state.active().lockSha256)
    assertTrue(installer.isRuntimePresentQuick())
  }

  @Test
  fun reinstallClearsVersionStoreAndCatalogCacheWhilePreservingUserData() {
    seedLegacy("2.11.2")
    assertNotNull(runBlocking { installCatalogPending(cacheEntry("2.12.0")) })
    installer.finalizePendingVersionTransaction()
    OpenChamberCatalogCache.store(layout, "2.12.0", "Notes", "https://example.com/releases/2.12.0")
    assertTrue(File(layout.catalogCacheDir, "2.12.0.json").isFile)
    File(layout.dataDir, "keep.txt").writeText("data")
    File(layout.workspaceDir, "keep.txt").writeText("project")
    File(layout.homeDir, ".keep").writeText("home")

    installer.prepareReinstall {}

    assertFalse(layout.versionStoreMarker.exists())
    assertFalse(layout.openChamberVersionsDir.exists())
    assertFalse(layout.appDir.exists())
    assertTrue(layout.catalogCacheDir.listFiles().orEmpty().isEmpty())
    assertNull(installer.versionState())
    assertTrue(File(layout.dataDir, "keep.txt").isFile)
    assertTrue(File(layout.workspaceDir, "keep.txt").isFile)
    assertTrue(File(layout.homeDir, ".keep").isFile)
  }
}
