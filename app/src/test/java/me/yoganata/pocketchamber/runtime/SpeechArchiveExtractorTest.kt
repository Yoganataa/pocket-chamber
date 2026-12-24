package me.yoganata.pocketchamber.runtime

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpeechArchiveExtractorTest {
  @get:Rule
  val temp = TemporaryFolder()

  private val extractor = SpeechArchiveExtractor(JvmFileSystemOps())

  private fun stageDir(): File =
    File(temp.root, "stage").apply { assertTrue(mkdirs() || isDirectory) }

  private fun archiveWith(entries: List<TarSpec>): File =
    temp.newFile().also { DebTestFactory.writeTarGz(it, entries) }

  private fun extract(entries: List<TarSpec>, maxBytes: Long = Long.MAX_VALUE): TarExtractionStats {
    val stage = stageDir()
    return runBlocking { extractor.extract(archiveWith(entries), stage, maxBytes) }
  }

  private var stageCounter = 0

  private fun freshStageDir(): File =
    File(temp.root, "stage-${stageCounter++}").apply { assertTrue(mkdirs() || isDirectory) }

  private fun expectExtractFailure(entries: List<TarSpec>, maxBytes: Long = Long.MAX_VALUE): RuntimeFailure {
    val stage = freshStageDir()
    val failure = runCatching {
      runBlocking { extractor.extract(archiveWith(entries), stage, maxBytes) }
    }.exceptionOrNull()
    assertTrue("expected RuntimeFailure but got $failure", failure is RuntimeFailure)
    assertEquals("extract", (failure as RuntimeFailure).step)
    assertTrue(
      "blocked entry leaked into stage",
      stage.listFiles().orEmpty().none { it.name == "evil.txt" || it.name == "evil" },
    )
    return failure
  }

  @Test
  fun extractsPackageTreeUnderDestinationRoot() {
    val entries = listOf(
      TarSpec.Dir("package/"),
      TarSpec.Dir("package/lib/"),
      TarSpec.Regular("package/index.js", "module.exports = 1;\n".toByteArray()),
      TarSpec.Regular("package/lib/util.js", "exports.ok = true;\n".toByteArray()),
      TarSpec.Dir("package/espeak-ng-data/"),
      TarSpec.Regular("package/espeak-ng-data/phontab", "phontab".toByteArray()),
    )
    val stage = stageDir()
    val stats = runBlocking { extractor.extract(archiveWith(entries), stage) }

    assertEquals(5, stats.entries)
    assertEquals(0, stats.symlinks)
    assertEquals(
      "module.exports = 1;\n".toByteArray().size +
        "exports.ok = true;\n".toByteArray().size +
        "phontab".toByteArray().size.toLong(),
      stats.bytesWritten,
    )
    assertEquals("module.exports = 1;\n", File(stage, "index.js").readText())
    assertEquals("exports.ok = true;\n", File(stage, "lib/util.js").readText())
    assertTrue(File(stage, "espeak-ng-data").isDirectory)
    assertEquals("phontab", File(stage, "espeak-ng-data/phontab").readText())

    // The package/ prefix is stripped into the destination itself, never nested.
    assertFalse(File(stage, "package").exists())
  }

  @Test
  fun acceptsLeadingDotSlashPackageEntries() {
    val stage = stageDir()
    val stats = runBlocking {
      extractor.extract(
        archiveWith(
          listOf(
            TarSpec.Regular("./package/package.json", "{}".toByteArray()),
            TarSpec.Regular("./package/index.js", "ok".toByteArray()),
          ),
        ),
        stage,
      )
    }
    assertEquals(2, stats.entries)
    assertEquals("{}", File(stage, "package.json").readText())
    assertEquals("ok", File(stage, "index.js").readText())
  }

  @Test
  fun rejectsEntriesOutsidePackageTree() {
    val cases = listOf(
      listOf(TarSpec.Regular("evil.txt", "evil".toByteArray())),
      listOf(TarSpec.Regular("other/index.js", "evil".toByteArray())),
      listOf(TarSpec.Regular("Package/index.js", "evil".toByteArray())),
      listOf(TarSpec.Dir("other/")),
    )
    for (entries in cases) {
      val failure = expectExtractFailure(entries)
      assertTrue(failure.message.orEmpty().contains("under package/"))
    }
    assertFalse(File(temp.root, "evil.txt").exists())
  }

  @Test
  fun rejectsTraversalAndAbsoluteEntryNames() {
    val cases = listOf(
      listOf(TarSpec.Regular("package/../evil.txt", "evil".toByteArray())),
      listOf(TarSpec.Regular("package/lib/../../evil.txt", "evil".toByteArray())),
      listOf(TarSpec.Regular("/package/index.js", "evil".toByteArray(), preserveAbsolutePath = true)),
      listOf(TarSpec.Regular("/etc/passwd", "evil".toByteArray(), preserveAbsolutePath = true)),
    )
    for (entries in cases) {
      expectExtractFailure(entries)
    }
    assertFalse(File(temp.root, "evil.txt").exists())
  }

  @Test
  fun blocksAbsoluteAndEscapingSymlinks() {
    val cases = listOf(
      listOf(TarSpec.Symlink("package/link", "/etc/passwd")),
      listOf(TarSpec.Symlink("package/link", "../../../../etc/passwd")),
      listOf(TarSpec.Dir("package/sub/"), TarSpec.Symlink("package/sub/link", "../../../escape")),
    )
    for (entries in cases) {
      val stage = stageDir()
      val failure = runCatching {
        runBlocking { extractor.extract(archiveWith(entries), stage) }
      }.exceptionOrNull()
      assertTrue("expected RuntimeFailure for $entries", failure is RuntimeFailure)
      assertTrue(
        "expected symlink rejection but got ${failure?.message}",
        failure!!.message.orEmpty().contains("symlink", ignoreCase = true),
      )
    }
  }

  @Test
  fun blocksHardlinksOutsidePackageTree() {
    val cases = listOf(
      listOf(
        TarSpec.Regular("package/index.js", "x".toByteArray()),
        TarSpec.Hardlink("package/hard", "/etc/passwd"),
      ),
      listOf(
        TarSpec.Regular("package/index.js", "x".toByteArray()),
        TarSpec.Hardlink("package/hard", "other/index.js"),
      ),
      listOf(
        TarSpec.Regular("package/index.js", "x".toByteArray()),
        TarSpec.Hardlink("package/hard", "package/../evil"),
      ),
      listOf(
        TarSpec.Regular("package/index.js", "x".toByteArray()),
        TarSpec.Hardlink("package/hard", "package/"),
      ),
    )
    for (entries in cases) {
      expectExtractFailure(entries)
    }
  }

  @Test
  fun allowsHardlinkWithinPackageTree() {
    val stage = stageDir()
    val stats = runBlocking {
      extractor.extract(
        archiveWith(
          listOf(
            TarSpec.Regular("package/index.js", "shared".toByteArray()),
            TarSpec.Hardlink("package/copy.js", "package/index.js"),
          ),
        ),
        stage,
      )
    }
    assertEquals(2, stats.entries)
    assertEquals("shared", File(stage, "copy.js").readText())
    assertTrue(java.nio.file.Files.isSameFile(File(stage, "index.js").toPath(), File(stage, "copy.js").toPath()))
  }

  @Test
  fun enforcesExtractionBudget() {
    val stage = stageDir()
    val failure = runCatching {
      runBlocking {
        extractor.extract(
          archiveWith(listOf(TarSpec.Regular("package/big.bin", ByteArray(100) { 1 }))),
          stage,
          maxBytes = 50L,
        )
      }
    }.exceptionOrNull()
    assertTrue(failure is RuntimeFailure)
    assertEquals("storage", (failure as RuntimeFailure).step)
    assertTrue(failure.message.orEmpty().contains("budget"))
  }

  @Test
  fun rejectsMalformedGzipArchive() {
    val stage = stageDir()
    val bad = temp.newFile().apply { writeText("not a gzip archive") }
    val failure = runCatching {
      runBlocking { extractor.extract(bad, stage) }
    }.exceptionOrNull()
    assertTrue(failure is RuntimeFailure)
    assertEquals("extract", (failure as RuntimeFailure).step)
  }
}
