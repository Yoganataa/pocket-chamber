package me.yoganata.pocketchamber.runtime

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RuntimeBundleExtractorTest {
  @get:Rule
  val temp = TemporaryFolder()

  private val extractor = RuntimeBundleExtractor(JvmFileSystemOps())

  private fun stageDir(): File =
    File(temp.root, "stage").apply { assertTrue(mkdirs() || isDirectory) }

  private fun bundleWith(entries: List<TarSpec>): File =
    temp.newFile().also { DebTestFactory.writeTarXz(it, entries) }

  private fun extract(entries: List<TarSpec>, maxBytes: Long = Long.MAX_VALUE): TarExtractionStats {
    val stage = stageDir()
    return runBlocking { extractor.extract(bundleWith(entries), stage, maxBytes) }
  }

  @Test
  fun extractsUsrAndOpenChamberWithLinksAndModes() {
    val stage = stageDir()
    val bundle = bundleWith(
      listOf(
        TarSpec.Dir("usr/", 0b111_101_101),
        TarSpec.Dir("usr/bin/", 0b111_101_101),
        TarSpec.Regular("usr/bin/node", "node-body".toByteArray(), 0b111_101_101),
        TarSpec.Symlink("usr/bin/sh", "node"),
        TarSpec.Hardlink("usr/bin/node-hard", "usr/bin/node"),
        TarSpec.Dir("openchamber/", 0b111_101_101),
        TarSpec.Regular("openchamber/cli.js", "console.log('ok')".toByteArray(), 0b110_100_100),
        TarSpec.Symlink("openchamber/link.js", "cli.js"),
      ),
    )
    val stats = runBlocking { extractor.extract(bundle, stage) }
    assertEquals(8, stats.entries)
    assertEquals(2, stats.symlinks)
    val expectedBytes = "node-body".toByteArray().size + "console.log('ok')".toByteArray().size
    assertEquals(expectedBytes.toLong(), stats.bytesWritten)

    val node = File(stage, "usr/bin/node")
    assertEquals("node-body", node.readText())
    assertTrue(Files.isExecutable(node.toPath()))
    assertTrue(Files.getPosixFilePermissions(node.toPath()).contains(PosixFilePermission.OWNER_EXECUTE))

    val sh = File(stage, "usr/bin/sh").toPath()
    assertTrue(Files.isSymbolicLink(sh))
    assertEquals(Path.of("node"), Files.readSymbolicLink(sh))

    val hard = File(stage, "usr/bin/node-hard").toPath()
    assertTrue(Files.isRegularFile(hard, LinkOption.NOFOLLOW_LINKS))
    assertTrue(Files.isSameFile(node.toPath(), hard))

    val cli = File(stage, "openchamber/cli.js")
    assertEquals("console.log('ok')", cli.readText())
    val link = File(stage, "openchamber/link.js").toPath()
    assertTrue(Files.isSymbolicLink(link))
    assertEquals(Path.of("cli.js"), Files.readSymbolicLink(link))
  }

  @Test
  fun mapsAbsoluteTermuxSymlinkRelativeWithinUsr() {
    val stage = stageDir()
    val bundle = bundleWith(
      listOf(
        TarSpec.Dir("usr/"),
        TarSpec.Dir("usr/bin/"),
        TarSpec.Regular("usr/bin/node", "node".toByteArray(), 0b111_101_101),
        TarSpec.Symlink("./usr/bin/tool-link", "/data/data/com.termux/files/usr/bin/node"),
      ),
    )
    runBlocking { extractor.extract(bundle, stage) }
    val link = File(stage, "usr/bin/tool-link").toPath()
    assertTrue(Files.isSymbolicLink(link))
    assertEquals(Path.of("node"), Files.readSymbolicLink(link))
  }

  @Test
  fun rejectsEntriesOutsideBundleTrees() {
    val stage = stageDir()
    val failure = runCatching {
      runBlocking {
        extractor.extract(bundleWith(listOf(TarSpec.Regular("evil.txt", "no".toByteArray()))), stage)
      }
    }.exceptionOrNull()
    assertTrue(failure is RuntimeFailure)
    assertEquals("extract", (failure as RuntimeFailure).step)
    assertTrue(failure.message.orEmpty().contains("usr/ or openchamber/"))
    assertFalse(File(stage, "evil.txt").exists())
  }

  @Test
  fun blocksPathTraversalAndAbsoluteEntryNames() {
    val stage = stageDir()
    for (entries in listOf(
      listOf(TarSpec.Regular("usr/../../../../evil.txt", "evil".toByteArray())),
      listOf(TarSpec.Regular("/usr/bin/evil.txt", "evil".toByteArray(), preserveAbsolutePath = true)),
    )) {
      val failure = runCatching {
        runBlocking { extractor.extract(bundleWith(entries), stage) }
      }.exceptionOrNull()
      assertTrue(failure is RuntimeFailure)
      assertEquals("extract", (failure as RuntimeFailure).step)
    }
    assertFalse(File(temp.root, "evil.txt").exists())
    assertFalse(File(stage, "usr/bin/evil.txt").exists())
  }

  @Test
  fun blocksRelativeSymlinkEscapesAndCrossTreeLinks() {
    val cases = listOf(
      listOf(TarSpec.Symlink("usr/bin/escape", "../../openchamber/cli.js")),
      listOf(TarSpec.Symlink("usr/bin/escape", "../../../etc/passwd")),
      listOf(TarSpec.Symlink("openchamber/escape", "../usr/bin/node")),
    )
    for (entries in cases) {
      val stage = stageDir()
      val failure = runCatching {
        runBlocking { extractor.extract(bundleWith(entries), stage) }
      }.exceptionOrNull()
      assertTrue("expected RuntimeFailure for $entries", failure is RuntimeFailure)
      assertTrue(failure!!.message.orEmpty().contains("symlink"))
    }
  }

  @Test
  fun blocksAbsoluteSymlinksOutsideUsrTree() {
    val cases = listOf(
      listOf(TarSpec.Symlink("usr/bin/passwd", "/etc/passwd")),
      listOf(TarSpec.Symlink("openchamber/abs", "/data/data/com.termux/files/usr/bin/node")),
    )
    for (entries in cases) {
      val stage = stageDir()
      val failure = runCatching {
        runBlocking { extractor.extract(bundleWith(entries), stage) }
      }.exceptionOrNull()
      assertTrue(failure is RuntimeFailure)
      assertEquals("extract", (failure as RuntimeFailure).step)
    }
  }

  @Test
  fun blocksCrossTreeAndTraversalHardlinks() {
    val cases = listOf(
      listOf(
        TarSpec.Regular("usr/bin/node", "x".toByteArray()),
        TarSpec.Hardlink("openchamber/evil", "usr/bin/node"),
      ),
      listOf(
        TarSpec.Regular("usr/bin/node", "x".toByteArray()),
        TarSpec.Hardlink("usr/evil", "usr/../../etc/passwd"),
      ),
      listOf(TarSpec.Hardlink("usr/abs", "/etc/passwd")),
      listOf(TarSpec.Hardlink("openchamber/outside", "../elsewhere")),
    )
    for (entries in cases) {
      val stage = stageDir()
      val failure = runCatching {
        runBlocking { extractor.extract(bundleWith(entries), stage) }
      }.exceptionOrNull()
      assertTrue(failure is RuntimeFailure)
      assertEquals("extract", (failure as RuntimeFailure).step)
    }
  }

  @Test
  fun enforcesExtractionBudget() {
    val stage = stageDir()
    val failure = runCatching {
      runBlocking {
        extractor.extract(
          bundleWith(listOf(TarSpec.Regular("usr/bin/node", ByteArray(100) { 1 }))),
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
  fun rejectsMalformedXzBundle() {
    val stage = stageDir()
    val bad = temp.newFile().apply { writeText("not an xz archive") }
    val failure = runCatching {
      runBlocking { extractor.extract(bad, stage) }
    }.exceptionOrNull()
    assertTrue(failure is RuntimeFailure)
    assertEquals("extract", (failure as RuntimeFailure).step)
  }
}
