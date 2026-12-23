package me.yoganata.pocketchamber.runtime

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class ProjectSummary(
  val name: String,
  val fileCount: Int,
  val totalBytes: Long,
)

data class ProjectExportSummary(
  val files: Int,
  val skippedLinks: Int,
)

/** Projects are top-level folders in the app-internal workspace. Imports stage outside the workspace first. */
class ProjectStore(
  private val workspaceDir: File,
  private val stagingDir: File,
) {
  fun listProjects(): List<ProjectSummary> {
    ensureWorkspace()
    val children = workspaceDir.listFiles()
      ?: throw RuntimeFailure("projects", "Unable to read the workspace directory.", "Check app storage and retry.")
    return children
      .filter { it.isDirectory && !Files.isSymbolicLink(it.toPath()) }
      .sortedBy { it.name.lowercase() }
      .map { summary(it.name, it) }
  }

  /**
   * Writes [output] as a zip of [name]. Symbolic links are skipped rather than followed
   * so an export can never escape the project folder. The output stream is closed.
   */
  fun exportProject(name: String, output: OutputStream): ProjectExportSummary {
    val projectDir = resolveProject(name)
    var files = 0
    var skipped = 0
    try {
      ZipOutputStream(BufferedOutputStream(output)).use { zip ->
        fun walk(dir: File, prefix: String) {
          val children = dir.listFiles()
            ?: throw IOException("Unable to list directory: ${dir.absolutePath}")
          for (child in children.sortedBy { it.name }) {
            val path = child.toPath()
            val relative = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
            when {
              Files.isSymbolicLink(path) -> skipped++
              Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) -> {
                zip.putNextEntry(ZipEntry("$relative/"))
                zip.closeEntry()
                walk(child, relative)
              }
              Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) -> {
                zip.putNextEntry(ZipEntry(relative))
                Files.newInputStream(path).use { input -> input.copyTo(zip) }
                zip.closeEntry()
                files++
              }
              else -> skipped++
            }
          }
        }
        if (projectDir.listFiles()?.isEmpty() == true) {
          // Zip with no entries is not useful; keep a single directory entry for an empty project.
          zip.putNextEntry(ZipEntry("${projectDir.name}/"))
          zip.closeEntry()
        }
        walk(projectDir, "")
      }
    } catch (e: IOException) {
      throw RuntimeFailure(
        "projects",
        "Could not export \"$name\": ${e.message ?: e::class.java.simpleName}",
        "Choose another destination and retry.",
        e,
      )
    }
    return ProjectExportSummary(files, skipped)
  }

  /** Extracts a zip safely (no absolute paths, traversal, or writes outside the staged project). */
  fun importZip(input: InputStream, suggestedName: String): ProjectSummary =
    importProject(sanitizeName(suggestedName, stripZipSuffix = true)) { stage ->
      var entries = 0
      try {
        ZipInputStream(BufferedInputStream(input)).use { zip ->
          val stageCanonical = stage.canonicalFile
          val stagePrefix = stageCanonical.path + File.separator
          while (true) {
            val entry = zip.nextEntry ?: break
            val normalized = entry.name.replace('\\', '/')
            rejectUnsafeEntry(normalized)
            val parts = normalized.split('/').filter { it.isNotEmpty() && it != "." }
            if (parts.isEmpty()) {
              zip.closeEntry()
              continue
            }
            val target = parts.fold(stage) { current, part -> File(current, part) }
            val canonical = target.canonicalFile
            if (canonical != stageCanonical && !canonical.path.startsWith(stagePrefix)) {
              throw unsafeArchive(normalized)
            }
            if (entry.isDirectory) {
              if (!target.isDirectory && !target.mkdirs()) {
                throw IOException("Unable to create directory: ${target.absolutePath}")
              }
            } else {
              val parent = target.parentFile
                ?: throw unsafeArchive(normalized)
              if (!parent.isDirectory && !parent.mkdirs()) {
                throw IOException("Unable to create directory: ${parent.absolutePath}")
              }
              Files.newOutputStream(target.toPath()).use { output -> zip.copyTo(output) }
            }
            entries++
            zip.closeEntry()
          }
        }
      } catch (e: IOException) {
        throw RuntimeFailure(
          "projects",
          "Could not import archive: ${e.message ?: e::class.java.simpleName}",
          "Check free storage and try another archive.",
          e,
        )
      }
      if (entries == 0) {
        throw RuntimeFailure(
          "projects",
          "The archive is empty.",
          "Choose a .zip that contains at least one file.",
        )
      }
    }

  /** Copies a folder through [copy] into a staged project and moves it into the workspace. */
  fun importFolder(suggestedName: String, copy: (File) -> Unit): ProjectSummary =
    importProject(sanitizeName(suggestedName, stripZipSuffix = false)) { stage -> copy(stage) }

  private fun importProject(preparedName: String, populate: (File) -> Unit): ProjectSummary {
    ensureWorkspace()
    if (!stagingDir.isDirectory && !stagingDir.mkdirs()) {
      throw RuntimeFailure("projects", "Unable to create the project staging directory.", "Check app storage and retry.")
    }
    val stage = File(stagingDir, "stage-${UUID.randomUUID()}")
    if (!stage.mkdirs()) {
      throw RuntimeFailure("projects", "Unable to create a staging folder.", "Check app storage and retry.")
    }
    val targetName = uniqueName(preparedName)
    val target = File(workspaceDir, targetName)
    try {
      try {
        populate(stage)
      } catch (e: RuntimeFailure) {
        throw e
      } catch (e: IOException) {
        throw RuntimeFailure(
          "projects",
          "Could not import the project: ${e.message ?: e::class.java.simpleName}",
          "Check free storage and try again.",
          e,
        )
      } catch (e: SecurityException) {
        throw RuntimeFailure(
          "projects",
          "Could not read the selected folder: ${e.message ?: "permission denied"}",
          "Select the folder again from the system picker.",
          e,
        )
      }
      try {
        FileTrees.moveAtomically(stage, target)
      } catch (e: IOException) {
        throw RuntimeFailure(
          "projects",
          "Could not place the imported project in the workspace: ${e.message ?: e::class.java.simpleName}",
          "Check free storage and retry.",
          e,
        )
      }
    } finally {
      if (Files.exists(stage.toPath(), LinkOption.NOFOLLOW_LINKS)) {
        FileTrees.deleteTree(stage)
      }
    }
    return summary(targetName, target)
  }

  private fun rejectUnsafeEntry(name: String) {
    if (
      name.isBlank() ||
      name.startsWith("/") ||
      name.startsWith("~") ||
      DRIVE_PREFIX.containsMatchIn(name) ||
      name.contains('\u0000') ||
      name.split('/').any { it == ".." }
    ) {
      throw unsafeArchive(name)
    }
  }

  private fun unsafeArchive(name: String): RuntimeFailure =
    RuntimeFailure(
      "projects",
      "Archive contains an unsafe path: ${name.take(160)}",
      "The archive was rejected. No files were imported.",
    )

  private fun ensureWorkspace() {
    if (!workspaceDir.isDirectory && !workspaceDir.mkdirs()) {
      throw RuntimeFailure("projects", "Unable to create the workspace directory.", "Check app storage and retry.")
    }
  }

  private fun resolveProject(name: String): File {
    if (
      name.isBlank() ||
      name == "." ||
      name == ".." ||
      name.contains('/') ||
      name.contains('\\') ||
      name.any { it.code < 32 }
    ) {
      throw RuntimeFailure("projects", "Invalid project name.", "Refresh the project list and retry.")
    }
    val dir = File(workspaceDir, name)
    val workspaceCanonical = workspaceDir.canonicalFile
    val canonical = dir.canonicalFile
    if (!canonical.path.startsWith(workspaceCanonical.path + File.separator)) {
      throw RuntimeFailure("projects", "Project path is outside the workspace.", "Refresh the project list and retry.")
    }
    if (!dir.isDirectory || Files.isSymbolicLink(dir.toPath())) {
      throw RuntimeFailure("projects", "Project \"$name\" was not found.", "Refresh the project list.")
    }
    return dir
  }

  private fun summary(name: String, dir: File): ProjectSummary {
    var files = 0
    var bytes = 0L
    fun visit(current: File) {
      val children = current.listFiles() ?: return
      for (child in children) {
        val path = child.toPath()
        if (Files.isSymbolicLink(path)) continue
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
          visit(child)
        } else if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
          files++
          bytes += try {
            Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).size()
          } catch (e: IOException) {
            0L
          }
        }
      }
    }
    visit(dir)
    return ProjectSummary(name = name, fileCount = files, totalBytes = bytes)
  }

  private fun uniqueName(base: String): String {
    if (!File(workspaceDir, base).exists()) return base
    for (index in 2..MAX_NAME_ATTEMPTS) {
      val candidate = "$base ($index)"
      if (!File(workspaceDir, candidate).exists()) return candidate
    }
    throw RuntimeFailure(
      "projects",
      "Too many projects named \"$base\".",
      "Rename or remove an existing project before importing another.",
    )
  }

  private fun sanitizeName(raw: String, stripZipSuffix: Boolean): String {
    var name = raw.trim()
    if (stripZipSuffix && name.endsWith(".zip", ignoreCase = true)) {
      name = name.dropLast(4)
    }
    val cleaned = buildString {
      for (ch in name) {
        append(
          when {
            ch in ILLEGAL_NAME_CHARS || ch.code < 32 -> '_'
            else -> ch
          },
        )
      }
    }.trim().trim('.').trim()
    val bounded = cleaned.take(MAX_NAME_CHARS).trim().trimEnd('.').trim()
    return if (bounded.isEmpty() || bounded == "." || bounded == "..") "imported-project" else bounded
  }

  companion object {
    private const val MAX_NAME_CHARS = 80
    private const val MAX_NAME_ATTEMPTS = 10_000
    private val DRIVE_PREFIX = Regex("^[A-Za-z]:")
    private const val ILLEGAL_NAME_CHARS = "/\\:*?\"<>|"
  }
}
