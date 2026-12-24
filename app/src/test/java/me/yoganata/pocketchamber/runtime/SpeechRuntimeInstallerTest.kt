package me.yoganata.pocketchamber.runtime

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpeechRuntimeInstallerTest {
  @get:Rule
  val temp = TemporaryFolder()

  private lateinit var layout: RuntimeLayout
  private lateinit var installer: SpeechRuntimeInstaller

  @Before
  fun setUp() {
    val filesRoot = File(temp.root, "files").apply { assertTrue(mkdirs() || isDirectory) }
    layout = RuntimeLayout(filesRoot)
    installer = SpeechRuntimeInstaller(
      layout = layout,
      downloader = HttpDownloader(),
      extractor = SpeechArchiveExtractor(JvmFileSystemOps()),
      availableBytes = { 1024L * 1024 * 1024 },
      preloadScript = { "// preload".toByteArray() },
    )
  }

  private fun archiveFor(pkg: SpeechPackage, overrideFile: Pair<String, String>? = null): File {
    val entries = ArrayList<TarSpec>()
    entries.add(TarSpec.Dir("package/"))
    for (file in pkg.requiredFiles) {
      val content = if (overrideFile?.first == file) overrideFile.second else "stub-$file"
      entries.add(TarSpec.Regular("package/$file", content.toByteArray()))
    }
    for (dir in pkg.requiredDirs) {
      entries.add(TarSpec.Dir("package/$dir/"))
      entries.add(TarSpec.Regular("package/$dir/stub.bin", "stub".toByteArray()))
    }
    return temp.newFile("${pkg.id}-${System.nanoTime()}.tgz").also {
      DebTestFactory.writeTarGz(it, entries)
    }
  }

  private fun validArchives(): List<Pair<SpeechPackage, File>> =
    listOf(
      SpeechRuntimeInstaller.PIPER to archiveFor(SpeechRuntimeInstaller.PIPER),
      SpeechRuntimeInstaller.SHERPA to archiveFor(SpeechRuntimeInstaller.SHERPA),
    )

  private fun archiveMissingRequiredFile(pkg: SpeechPackage): File {
    val entries = ArrayList<TarSpec>()
    entries.add(TarSpec.Dir("package/"))
    for (file in pkg.requiredFiles.drop(1)) {
      entries.add(TarSpec.Regular("package/$file", "stub-$file".toByteArray()))
    }
    return temp.newFile("${pkg.id}-incomplete.tgz").also {
      DebTestFactory.writeTarGz(it, entries)
    }
  }

  @Test
  fun commitsVerifiedPackagesWithMarkerAndPreload() {
    runBlocking { installer.installVerifiedPackages(validArchives()) }

    assertTrue(installer.isInstalled())
    val status = installer.status()
    assertTrue(status.installed)
    assertTrue(status.bytes > 0L)
    assertEquals(SpeechRuntimeInstaller.MARKER, layout.speechMarker.readText().trim())
    assertEquals("// preload", layout.speechPreloadFile.readText())
    for (pkg in SpeechRuntimeInstaller.PACKAGES) {
      for (file in pkg.requiredFiles) {
        assertTrue("missing $file", File(layout.speechDir, "${pkg.id}/$file").isFile)
      }
      for (dir in pkg.requiredDirs) {
        assertTrue("missing $dir", File(layout.speechDir, "${pkg.id}/$dir").isDirectory)
      }
    }
    assertFalse(layout.speechStagingDir.exists())
    assertFalse(layout.speechBackupDir.exists())
  }

  @Test
  fun stagesInPersistentSpeechDirectoryOutsideRuntime() {
    runBlocking { installer.installVerifiedPackages(validArchives()) }

    val speechPath = layout.speechDir.canonicalPath
    val runtimePath = layout.runtimeDir.canonicalPath
    assertFalse(speechPath.startsWith("$runtimePath${File.separator}"))
    assertFalse(
      layout.workspaceDir.canonicalPath.startsWith("$runtimePath${File.separator}"),
    )
  }

  @Test
  fun reinstallsOverExistingEngineAndRemovesBackup() {
    runBlocking { installer.installVerifiedPackages(validArchives()) }
    val updated = listOf(
      SpeechRuntimeInstaller.PIPER to archiveFor(
        SpeechRuntimeInstaller.PIPER,
        overrideFile = "piper-phonemize.node.js" to "updated-piper",
      ),
      SpeechRuntimeInstaller.SHERPA to archiveFor(SpeechRuntimeInstaller.SHERPA),
    )
    runBlocking { installer.installVerifiedPackages(updated) }

    assertTrue(installer.isInstalled())
    assertEquals("updated-piper", File(layout.speechDir, "piper-phonemize/piper-phonemize.node.js").readText())
    assertFalse(layout.speechBackupDir.exists())
    assertFalse(layout.speechStagingDir.exists())
  }

  @Test
  fun failedPackageLeavesPreviousInstallationIntact() {
    runBlocking { installer.installVerifiedPackages(validArchives()) }

    val broken = listOf(
      SpeechRuntimeInstaller.PIPER to archiveFor(
        SpeechRuntimeInstaller.PIPER,
        overrideFile = "piper-phonemize.node.js" to "should-not-commit",
      ),
      SpeechRuntimeInstaller.SHERPA to archiveMissingRequiredFile(SpeechRuntimeInstaller.SHERPA),
    )
    val failure = runCatching {
      runBlocking { installer.installVerifiedPackages(broken) }
    }.exceptionOrNull()

    assertTrue(failure is RuntimeFailure)
    assertEquals("extract", (failure as RuntimeFailure).step)
    assertTrue(installer.isInstalled())
    assertEquals("// preload", layout.speechPreloadFile.readText())
    assertEquals(
      "stub-piper-phonemize.node.js",
      File(layout.speechDir, "piper-phonemize/piper-phonemize.node.js").readText(),
    )
    assertFalse(layout.speechStagingDir.exists())
  }

  @Test
  fun incompletePackageIsNotCommitted() {
    val broken = listOf(
      SpeechRuntimeInstaller.PIPER to archiveFor(SpeechRuntimeInstaller.PIPER),
      SpeechRuntimeInstaller.SHERPA to archiveMissingRequiredFile(SpeechRuntimeInstaller.SHERPA),
    )
    val failure = runCatching {
      runBlocking { installer.installVerifiedPackages(broken) }
    }.exceptionOrNull()

    assertTrue(failure is RuntimeFailure)
    assertEquals("extract", (failure as RuntimeFailure).step)
    assertFalse(installer.isInstalled())
    assertFalse(layout.speechDir.exists())
    assertFalse(layout.speechStagingDir.exists())
  }

  @Test
  fun rejectsArchiveEntryOutsidePackageTree() {
    val unsafe = temp.newFile("unsafe.tgz").also {
      DebTestFactory.writeTarGz(
        it,
        listOf(
          TarSpec.Dir("package/"),
          TarSpec.Regular("evil.txt", "evil".toByteArray()),
        ),
      )
    }
    val failure = runCatching {
      runBlocking {
        installer.installVerifiedPackages(
          listOf(SpeechRuntimeInstaller.PIPER to unsafe),
        )
      }
    }.exceptionOrNull()

    assertTrue(failure is RuntimeFailure)
    assertEquals("extract", (failure as RuntimeFailure).step)
    assertFalse(installer.isInstalled())
    assertFalse(layout.speechDir.exists())
    assertFalse(layout.speechStagingDir.exists())
  }

  @Test
  fun tamperedMarkerOrMissingFileReportsNotInstalled() {
    runBlocking { installer.installVerifiedPackages(validArchives()) }
    assertTrue(installer.isInstalled())

    val marker = layout.speechMarker.readText()
    layout.speechMarker.writeText("tampered\n")
    assertFalse(installer.isInstalled())
    layout.speechMarker.writeText(marker)
    assertTrue(installer.isInstalled())

    val sherpaIndex = File(layout.speechDir, "sherpa-onnx/index.js")
    val original = sherpaIndex.readText()
    sherpaIndex.delete()
    assertFalse(installer.isInstalled())
    sherpaIndex.writeText(original)
    assertTrue(installer.isInstalled())
  }

  @Test
  fun removeDeletesEngineAndClearsCache() {
    runBlocking { installer.installVerifiedPackages(validArchives()) }
    layout.ensureDir(layout.speechCacheDir)
    File(layout.speechCacheDir, "piper.tgz").writeText("cached")

    installer.remove()

    assertFalse(installer.isInstalled())
    assertFalse(layout.speechDir.exists())
    assertFalse(layout.speechStagingDir.exists())
    assertFalse(layout.speechBackupDir.exists())
    assertTrue(layout.speechCacheDir.isDirectory)
    assertTrue(layout.speechCacheDir.listFiles().orEmpty().isEmpty())
  }
}
