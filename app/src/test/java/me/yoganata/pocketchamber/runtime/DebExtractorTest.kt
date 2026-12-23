package me.yoganata.pocketchamber.runtime

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DebExtractorTest {
  @get:Rule
  val temp = TemporaryFolder()

  private val extractor = DebExtractor(JvmFileSystemOps())

  private fun stageDir(): File =
    File(temp.root, "stage").apply { assertTrue(mkdirs() || isDirectory) }

  private fun debWith(entries: List<TarSpec>): File =
    temp.newFile().also { DebTestFactory.writeDeb(it, entries) }

  private fun extract(entries: List<TarSpec>): DebExtractionStats {
    val stage = stageDir()
    return runBlocking { extractor.extract(debWith(entries), stage) }
  }

  @Test
  fun extractsRegularFilesSymlinksHardlinksAndModes() {
    val stage = stageDir()
    val deb = debWith(
      listOf(
        TarSpec.Dir("data/data/com.termux/files/usr/bin/", 0b111_101_101),
        TarSpec.Regular(
          "data/data/com.termux/files/usr/bin/tool",
          "#!/system/bin/sh\necho ok\n".toByteArray(),
          0b111_101_101,
        ),
        TarSpec.Dir("data/data/com.termux/files/usr/share/", 0b111_101_101),
        TarSpec.Regular(
          "data/data/com.termux/files/usr/share/data.txt",
          "hello".toByteArray(),
          0b110_100_100,
        ),
        TarSpec.Symlink("data/data/com.termux/files/usr/bin/tool-link", "tool"),
        TarSpec.Hardlink(
          "data/data/com.termux/files/usr/share/data-hard.txt",
          "data/data/com.termux/files/usr/share/data.txt",
        ),
        TarSpec.Regular("usr/share/doc/ignored.txt", "no".toByteArray()),
      ),
    )
    val stats = runBlocking { extractor.extract(deb, stage) }
    assertEquals(6, stats.entries)
    assertEquals(1, stats.symlinks)

    val tool = File(stage, "bin/tool")
    assertEquals("#!/system/bin/sh\necho ok\n", tool.readText())
    assertTrue(Files.isExecutable(tool.toPath()))
    assertTrue(Files.getPosixFilePermissions(tool.toPath()).contains(PosixFilePermission.OWNER_EXECUTE))

    val data = File(stage, "share/data.txt")
    assertEquals("hello", data.readText())
    assertFalse(Files.isExecutable(data.toPath()))

    val link = File(stage, "bin/tool-link").toPath()
    assertTrue(Files.isSymbolicLink(link))
    assertEquals(Path.of("tool"), Files.readSymbolicLink(link))

    val hard = File(stage, "share/data-hard.txt").toPath()
    assertTrue(Files.isRegularFile(hard, LinkOption.NOFOLLOW_LINKS))
    assertTrue(Files.isSameFile(data.toPath(), hard))
    assertFalse(File(stage, "usr/share/doc/ignored.txt").exists())
    assertFalse(File(stage, "usr").exists())
  }

  @Test
  fun rewritesAbsoluteTermuxSymlinkTargetToRelative() {
    val stage = stageDir()
    val deb = debWith(
      listOf(
        TarSpec.Symlink(
          "data/data/com.termux/files/usr/bin/tool-link",
          "/data/data/com.termux/files/usr/bin/tool",
        ),
      ),
    )
    runBlocking { extractor.extract(deb, stage) }
    val link = File(stage, "bin/tool-link").toPath()
    assertEquals(Path.of("tool"), Files.readSymbolicLink(link))
  }

  @Test
  fun blocksPathTraversalEntry() {
    val stage = stageDir()
    val deb = debWith(
      listOf(
        TarSpec.Regular(
          "data/data/com.termux/files/usr/../../../../evil.txt",
          "evil".toByteArray(),
        ),
      ),
    )
    val failure = runCatching { runBlocking { extractor.extract(deb, stage) } }.exceptionOrNull()
    assertTrue(failure is RuntimeFailure)
    assertEquals("extract", (failure as RuntimeFailure).step)
    assertFalse(File(temp.root, "evil.txt").exists())
  }

  @Test
  fun blocksAbsoluteArchiveEntryName() {
    val stage = stageDir()
    val deb = debWith(
      listOf(
        TarSpec.Regular(
          "/data/data/com.termux/files/usr/evil.txt",
          "evil".toByteArray(),
          preserveAbsolutePath = true,
        ),
      ),
    )
    val failure = runCatching { runBlocking { extractor.extract(deb, stage) } }.exceptionOrNull()
    assertTrue(failure is RuntimeFailure)
  }

  @Test
  fun blocksRelativeSymlinkEscape() {
    val stage = stageDir()
    val deb = debWith(
      listOf(
        TarSpec.Symlink(
          "data/data/com.termux/files/usr/bin/escape",
          "../../../../../etc/passwd",
        ),
      ),
    )
    val failure = runCatching { runBlocking { extractor.extract(deb, stage) } }.exceptionOrNull()
    assertTrue(failure is RuntimeFailure)
    assertFalse(Files.exists(File(stage, "bin/escape").toPath(), LinkOption.NOFOLLOW_LINKS))
  }

  @Test
  fun blocksAbsoluteSymlinkOutsideTermuxPrefix() {
    val stage = stageDir()
    val deb = debWith(
      listOf(
        TarSpec.Symlink("data/data/com.termux/files/usr/bin/passwd", "/etc/passwd"),
      ),
    )
    val failure = runCatching { runBlocking { extractor.extract(deb, stage) } }.exceptionOrNull()
    assertTrue(failure is RuntimeFailure)
  }

  @Test
  fun blocksHardlinkTraversal() {
    val stage = stageDir()
    val deb = debWith(
      listOf(TarSpec.Hardlink("data/data/com.termux/files/usr/share/x", "../../../etc/passwd")),
    )
    val failure = runCatching { runBlocking { extractor.extract(deb, stage) } }.exceptionOrNull()
    assertTrue(failure is RuntimeFailure)
  }

  @Test
  fun blocksWriteThroughPreexistingSymlinkedDirectoryOutsideRoot() {
    val stage = stageDir()
    val outside = temp.newFolder("outside")
    Files.createSymbolicLink(File(stage, "share").toPath(), outside.toPath())
    val deb = debWith(
      listOf(TarSpec.Regular("data/data/com.termux/files/usr/share/evil.txt", "evil".toByteArray())),
    )
    val failure = runCatching { runBlocking { extractor.extract(deb, stage) } }.exceptionOrNull()
    assertTrue(failure is RuntimeFailure)
    assertFalse(File(outside, "evil.txt").exists())
  }

  @Test
  fun blocksWriteThroughInternalSymlinkedDirectory() {
    val stage = stageDir()
    File(stage, "real").mkdirs()
    Files.createSymbolicLink(File(stage, "share").toPath(), File(stage, "real").toPath())
    val deb = debWith(
      listOf(TarSpec.Regular("data/data/com.termux/files/usr/share/evil.txt", "evil".toByteArray())),
    )
    val failure = runCatching { runBlocking { extractor.extract(deb, stage) } }.exceptionOrNull()
    assertTrue(failure is RuntimeFailure)
    assertTrue(failure!!.message.orEmpty().contains("symlinked directory"))
    assertFalse(File(stage, "real/evil.txt").exists())
  }

  @Test
  fun refusesToReplaceSymlinkWithDirectory() {
    val stage = stageDir()
    val deb = debWith(
      listOf(
        TarSpec.Symlink("data/data/com.termux/files/usr/share", "share-real"),
        TarSpec.Dir("data/data/com.termux/files/usr/share/", 0b111_101_101),
      ),
    )
    val failure = runCatching { runBlocking { extractor.extract(deb, stage) } }.exceptionOrNull()
    assertTrue(failure is RuntimeFailure)
  }

  @Test
  fun ignoresEntriesOutsideTermuxPrefix() {
    val stage = stageDir()
    val deb = debWith(
      listOf(
        TarSpec.Regular("usr/bin/not-termux.txt", "no".toByteArray()),
        TarSpec.Dir("data/data/com.termux/files/usr/share/", 0b111_101_101),
      ),
    )
    val stats = runBlocking { extractor.extract(deb, stage) }
    assertEquals(1, stats.entries)
    assertFalse(File(stage, "bin/not-termux.txt").exists())
    assertTrue(File(stage, "share").isDirectory)
  }

  @Test
  fun failsWhenDataMemberIsMissing() {
    val stage = stageDir()
    val deb = temp.newFile()
    DebTestFactory.writeRawDeb(deb, listOf("debian-binary" to "2.0\n".toByteArray()))
    val failure = runCatching { runBlocking { extractor.extract(deb, stage) } }.exceptionOrNull()
    assertTrue(failure is RuntimeFailure)
    assertTrue(failure!!.message.orEmpty().contains("data.tar.xz"))
  }

  @Test
  fun preservesExistingFileReplacementSemantics() {
    val stage = stageDir()
    File(stage, "share").mkdirs()
    File(stage, "share/a.txt").writeText("old")
    val deb = debWith(
      listOf(TarSpec.Regular("data/data/com.termux/files/usr/share/a.txt", "new".toByteArray())),
    )
    runBlocking { extractor.extract(deb, stage) }
    assertEquals("new", File(stage, "share/a.txt").readText())
    assertNotEquals("old", File(stage, "share/a.txt").readText())
  }
}
