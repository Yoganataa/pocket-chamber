package me.yoganata.pocketchamber.runtime

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectStoreTest {
  @get:Rule
  val temp = TemporaryFolder()

  private fun newStore(): ProjectStore =
    ProjectStore(
      workspaceDir = File(temp.root, "workspace"),
      stagingDir = File(temp.root, "project-staging"),
    )

  private fun zipOf(vararg entries: Pair<String, String>): ByteArray {
    val bytes = ByteArrayOutputStream()
    ZipOutputStream(bytes).use { zip ->
      for ((name, content) in entries) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(content.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
      }
    }
    return bytes.toByteArray()
  }

  @Test
  fun importZipExtractsFilesAndRenamesDuplicates() {
    val store = newStore()
    val archive = zipOf(
      "notes/hello.txt" to "hello",
      "README.md" to "readme",
    )

    val first = store.importZip(ByteArrayInputStream(archive), "demo-project.zip")
    assertEquals("demo-project", first.name)
    assertEquals(2, first.fileCount)
    assertEquals(11L, first.totalBytes)
    val workspace = File(temp.root, "workspace")
    assertEquals("hello", File(workspace, "demo-project/notes/hello.txt").readText())
    assertEquals("readme", File(workspace, "demo-project/README.md").readText())

    val second = store.importZip(ByteArrayInputStream(archive), "demo-project.zip")
    assertEquals("demo-project (2)", second.name)
    assertTrue(File(workspace, "demo-project (2)/README.md").isFile)
    val staging = File(temp.root, "project-staging")
    assertTrue(!staging.exists() || staging.list().isNullOrEmpty())
  }

  @Test
  fun importZipRejectsTraversalAndLeavesNoFilesBehind() {
    val unsafeNames = listOf(
      "../escape.txt",
      "notes/../../escape.txt",
      "/absolute.txt",
      "..\\escape.txt",
      "C:/escape.txt",
    )
    for (unsafe in unsafeNames) {
      val store = newStore()
      val archive = zipOf("safe.txt" to "ok", unsafe to "bad")
      val error = assertThrows(RuntimeFailure::class.java) {
        store.importZip(ByteArrayInputStream(archive), "project")
      }
      assertTrue("Expected unsafe path rejection for $unsafe", error.message.orEmpty().contains("unsafe path"))
      val workspace = File(temp.root, "workspace")
      assertTrue(!workspace.exists() || workspace.list().isNullOrEmpty())
      val staging = File(temp.root, "project-staging")
      assertTrue(!staging.exists() || staging.list().isNullOrEmpty())
      assertFalse(File(temp.root, "escape.txt").exists())
      val outside = File(temp.root.parentFile, "escape.txt")
      assertFalse(outside.exists())
    }
  }

  @Test
  fun importZipRejectsEmptyArchive() {
    val store = newStore()
    val error = assertThrows(RuntimeFailure::class.java) {
      store.importZip(ByteArrayInputStream(ByteArray(0)), "empty.zip")
    }
    assertTrue(error.message.orEmpty().contains("empty"))
    assertTrue(store.listProjects().isEmpty())
  }

  @Test
  fun importZipSanitizesSuggestedName() {
    val store = newStore()
    val archive = zipOf("main.kt" to "fun main() {}")
    val summary = store.importZip(ByteArrayInputStream(archive), "..\\bad:name?.zip")
    assertEquals("_bad_name_", summary.name)
    assertEquals(1, summary.fileCount)
  }

  @Test
  fun importFolderCopiesStagedTree() {
    val store = newStore()
    val summary = store.importFolder("sample") { stage ->
      File(stage, "src").mkdirs()
      File(stage, "src/main.kt").writeText("fun main() = Unit")
    }
    assertEquals("sample", summary.name)
    assertEquals(1, summary.fileCount)
    assertEquals("fun main() = Unit", File(temp.root, "workspace/sample/src/main.kt").readText())
  }

  @Test
  fun exportProjectWritesZipAndSkipsSymlinks() {
    val store = newStore()
    val workspace = File(temp.root, "workspace")
    val project = File(workspace, "alpha")
    File(project, "sub").mkdirs()
    File(project, "a.txt").writeText("abc")
    File(project, "sub/b.txt").writeText("de")
    Files.createSymbolicLink(File(project, "linked.txt").toPath(), File(project, "a.txt").toPath())

    val projects = store.listProjects()
    assertEquals(1, projects.size)
    assertEquals("alpha", projects.single().name)
    assertEquals(2, projects.single().fileCount)
    assertEquals(5L, projects.single().totalBytes)

    val output = ByteArrayOutputStream()
    val exported = store.exportProject("alpha", output)
    assertEquals(2, exported.files)
    assertEquals(1, exported.skippedLinks)

    val entries = linkedMapOf<String, String>()
    ZipInputStream(ByteArrayInputStream(output.toByteArray())).use { zip ->
      while (true) {
        val entry = zip.nextEntry ?: break
        if (!entry.isDirectory) {
          entries[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
        }
        zip.closeEntry()
      }
    }
    assertEquals(mapOf("a.txt" to "abc", "sub/b.txt" to "de"), entries)
  }

  @Test
  fun exportEmptyProjectWritesRootDirectory() {
    val store = newStore()
    File(temp.root, "workspace/empty").mkdirs()
    val output = ByteArrayOutputStream()
    val exported = store.exportProject("empty", output)
    assertEquals(0, exported.files)
    assertEquals(0, exported.skippedLinks)
    ZipInputStream(ByteArrayInputStream(output.toByteArray())).use { zip ->
      val entry = zip.nextEntry
      assertEquals("empty/", entry?.name)
    }
  }

  @Test
  fun listProjectsIgnoresLooseFilesAndSymlinks() {
    val store = newStore()
    val workspace = File(temp.root, "workspace")
    File(workspace, "zeta").mkdirs()
    File(workspace, "Alpha").mkdirs()
    File(workspace, "loose.txt").writeText("loose")
    Files.createSymbolicLink(File(workspace, "linked").toPath(), File(workspace, "zeta").toPath())

    val names = store.listProjects().map { it.name }
    assertEquals(listOf("Alpha", "zeta"), names)
  }

  @Test
  fun exportRejectsInvalidProjectNames() {
    val store = newStore()
    val output = ByteArrayOutputStream()
    assertThrows(RuntimeFailure::class.java) { store.exportProject("../outside", output) }
    assertThrows(RuntimeFailure::class.java) { store.exportProject("missing", output) }
  }
}
