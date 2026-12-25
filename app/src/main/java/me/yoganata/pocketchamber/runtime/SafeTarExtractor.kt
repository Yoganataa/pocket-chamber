package me.yoganata.pocketchamber.runtime

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive
import org.apache.commons.compress.archivers.ArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream

data class TarExtractionStats(
  val entries: Int,
  val symlinks: Int,
  val bytesWritten: Long,
)

/**
 * Maps raw archive entry names into paths relative to an extraction root. Implementations decide
 * which archive members are accepted and how links are confined; [SafeTarExtractor] enforces the
 * filesystem side of the policy.
 */
interface TarEntryMapper {
  fun mapEntryPath(rawName: String): String?

  /** Relative directory prefix under the extraction root that links from [relativePath] may not escape. */
  fun confinementRoot(relativePath: String): String

  /** Maps an absolute link target to a path relative to the extraction root, or throws. */
  fun mapAbsoluteLinkTarget(relativePath: String, rawTarget: String): String

  /** Maps a hardlink target name to a path relative to the extraction root, or throws. */
  fun mapHardlinkTarget(relativePath: String, rawLinkName: String): String
}

/**
 * Streams a tar archive into an existing root while blocking absolute names, `..` traversal,
 * writes through symlinked directories, symlink/hardlink escapes, and optional size overruns.
 * Regular modes, symlinks and hardlinks are preserved and directory modes are deferred until
 * all entries have been created.
 */
class SafeTarExtractor(
  private val fs: FileSystemOps = BionicFileSystemOps(),
) {
  suspend fun extract(
    tar: TarArchiveInputStream,
    destinationRoot: File,
    mapper: TarEntryMapper,
    maxBytes: Long = Long.MAX_VALUE,
    onLog: (String) -> Unit = {},
  ): TarExtractionStats {
    require(maxBytes >= 0L) { "maxBytes must not be negative" }
    val root = destinationRoot.canonicalFile
    if (!root.isDirectory) {
      throw RuntimeFailure("extract", "Extraction root does not exist: ${root.absolutePath}")
    }
    val archive: ArchiveInputStream<*> = tar
    val buffer = ByteArray(BUFFER_SIZE)
    val deferredDirModes = ArrayList<Pair<File, Int>>()
    var entries = 0
    var symlinks = 0
    var bytesWritten = 0L
    try {
      while (true) {
        coroutineContext.ensureActive()
        val entry = archive.nextEntry as? TarArchiveEntry ?: break
        val relative = mapper.mapEntryPath(entry.name) ?: continue
        val destination = resolveConfinedTarget(root, relative)
        when {
          entry.isDirectory -> {
            ensureDirectory(destination)
            val rawMode = entry.mode and POSIX_PERM_MASK
            val mode = if (rawMode == 0) DEFAULT_DIR_MODE else rawMode or OWNER_RWX
            deferredDirModes.add(destination to mode)
            entries++
          }
          entry.isSymbolicLink -> {
            createSymlink(root, destination, relative, mapper, entry.linkName)
            symlinks++
            entries++
          }
          entry.isLink -> {
            createHardlink(root, destination, relative, mapper, entry.linkName)
            entries++
          }
          entry.isFile -> {
            bytesWritten += writeRegularFile(
              tar = tar,
              destination = destination,
              entry = entry,
              buffer = buffer,
              remainingBudget = maxBytes - bytesWritten,
              maxBytes = maxBytes,
            )
            entries++
          }
          else -> onLog("Skipping unsupported tar entry: ${entry.name}")
        }
      }
    } catch (e: IOException) {
      throw RuntimeFailure("extract", "Failed to read tar archive: ${e.message}", cause = e)
    }
    deferredDirModes
      .sortedByDescending { it.first.path.length }
      .forEach { (dir, mode) -> applyMode(dir, mode) }
    return TarExtractionStats(entries = entries, symlinks = symlinks, bytesWritten = bytesWritten)
  }

  private fun resolveConfinedTarget(root: File, relativePath: String): File {
    val parts = relativePath.split('/').filter { it.isNotEmpty() && it != "." }
    if (parts.isEmpty()) {
      throw RuntimeFailure("extract", "Empty archive entry path")
    }
    var current = root
    for (index in 0 until parts.size - 1) {
      current = File(current, parts[index])
      val mode = fs.lstatMode(current.absolutePath) ?: continue
      when (mode and S_IFMT) {
        S_IFLNK -> throw RuntimeFailure(
          "extract",
          "Blocked write through symlinked directory: ${current.absolutePath}",
        )
        S_IFDIR -> Unit
        else -> throw RuntimeFailure(
          "extract",
          "Archive entry parent is not a directory: ${current.absolutePath}",
        )
      }
    }
    return File(current, parts.last())
  }

  private fun ensureDirectory(dir: File) {
    if (isSymlink(dir)) {
      throw RuntimeFailure("extract", "Refusing to replace symlink with directory: ${dir.absolutePath}")
    }
    if (dir.isDirectory) return
    if (dir.exists()) {
      throw RuntimeFailure("extract", "Path exists and is not a directory: ${dir.absolutePath}")
    }
    if (!dir.mkdirs() && !dir.isDirectory) {
      throw RuntimeFailure("extract", "Unable to create directory: ${dir.absolutePath}")
    }
  }

  private suspend fun writeRegularFile(
    tar: TarArchiveInputStream,
    destination: File,
    entry: TarArchiveEntry,
    buffer: ByteArray,
    remainingBudget: Long,
    maxBytes: Long,
  ): Long {
    destination.parentFile?.let(::ensureDirectory)
    removeExistingNode(destination)
    var written = 0L
    var remaining = remainingBudget
    try {
      FileOutputStream(destination).use { output ->
        while (true) {
          coroutineContext.ensureActive()
          val read = tar.read(buffer)
          if (read < 0) break
          if (read == 0) continue
          if (read > remaining) {
            throw RuntimeFailure(
              "storage",
              "Archive extraction exceeds the allowed size budget (${FileTrees.formatMegabytes(maxBytes)}).",
              "Free up storage and retry.",
            )
          }
          output.write(buffer, 0, read)
          written += read
          remaining -= read
        }
      }
    } catch (e: IOException) {
      throw RuntimeFailure("extract", "Failed to write ${destination.absolutePath}: ${e.message}", cause = e)
    }
    val rawMode = entry.mode and POSIX_PERM_MASK
    applyMode(destination, rawMode or OWNER_RW)
    return written
  }

  private fun createSymlink(
    root: File,
    destination: File,
    relativePath: String,
    mapper: TarEntryMapper,
    rawTarget: String,
  ) {
    if (rawTarget.isEmpty() || rawTarget.contains('\u0000')) {
      throw RuntimeFailure("extract", "Invalid symlink target for $relativePath")
    }
    val parentRelative = relativePath.substringBeforeLast('/', "")
    val confine = mapper.confinementRoot(relativePath)
    val effectiveTarget = if (rawTarget.startsWith("/")) {
      val mapped = mapper.mapAbsoluteLinkTarget(relativePath, rawTarget)
      if (!withinConfinement(mapped, confine)) {
        throw RuntimeFailure("extract", "Blocked absolute symlink outside confined tree: $relativePath -> $rawTarget")
      }
      relativeLink(parentRelative, mapped)
    } else {
      val normalized = normalizeJoined(parentRelative, rawTarget)
        ?: throw RuntimeFailure("extract", "Blocked relative symlink escape: $relativePath -> $rawTarget")
      if (!withinConfinement(normalized, confine)) {
        throw RuntimeFailure("extract", "Blocked relative symlink escape: $relativePath -> $rawTarget")
      }
      rawTarget
    }
    destination.parentFile?.let(::ensureDirectory)
    removeExistingNode(destination)
    fs.symlink(effectiveTarget, destination.absolutePath)
  }

  private fun createHardlink(
    root: File,
    destination: File,
    relativePath: String,
    mapper: TarEntryMapper,
    rawLinkName: String,
  ) {
    val targetRelative = mapper.mapHardlinkTarget(relativePath, rawLinkName)
    if (!withinConfinement(targetRelative, mapper.confinementRoot(relativePath))) {
      throw RuntimeFailure("extract", "Blocked cross-tree hardlink: $relativePath -> $rawLinkName")
    }
    val target = resolveConfinedTarget(root, targetRelative)
    if (isSymlink(target) || !target.isFile) {
      throw RuntimeFailure("extract", "Hardlink target missing or unsafe: $rawLinkName")
    }
    destination.parentFile?.let(::ensureDirectory)
    removeExistingNode(destination)
    fs.link(target.absolutePath, destination.absolutePath)
  }

  private fun removeExistingNode(file: File) {
    if (isSymlink(file)) {
      if (!file.delete()) throw RuntimeFailure("extract", "Unable to replace symlink: ${file.absolutePath}")
      return
    }
    if (!file.exists()) return
    if (file.isDirectory) {
      throw RuntimeFailure("extract", "Refusing to replace directory with file: ${file.absolutePath}")
    }
    if (!file.delete()) throw RuntimeFailure("extract", "Unable to replace file: ${file.absolutePath}")
  }

  private fun applyMode(file: File, mode: Int) {
    fs.chmod(file.absolutePath, mode)
  }

  private fun isSymlink(file: File): Boolean {
    val mode = fs.lstatMode(file.absolutePath) ?: return false
    return (mode and S_IFMT) == S_IFLNK
  }

  private fun relativeLink(fromDirRelative: String, toRelative: String): String {
    val from = fromDirRelative.split('/').filter { it.isNotEmpty() }
    val to = toRelative.split('/').filter { it.isNotEmpty() }
    var common = 0
    while (common < from.size && common < to.size && from[common] == to[common]) common++
    val parts = ArrayList<String>()
    repeat(from.size - common) { parts.add("..") }
    parts.addAll(to.drop(common))
    return parts.joinToString("/").ifEmpty { "." }
  }

  private fun normalizeJoined(parentRelative: String, target: String): String? {
    val stack = ArrayDeque<String>()
    val combined = if (parentRelative.isEmpty()) target else "$parentRelative/$target"
    for (part in combined.split('/')) {
      when (part) {
        "", "." -> continue
        ".." -> if (stack.isEmpty()) return null else stack.removeLast()
        else -> stack.addLast(part)
      }
    }
    return stack.joinToString("/")
  }

  private fun withinConfinement(normalizedPath: String, confinementRoot: String): Boolean {
    if (confinementRoot.isEmpty()) return true
    return normalizedPath == confinementRoot || normalizedPath.startsWith("$confinementRoot/")
  }

  companion object {
    private const val BUFFER_SIZE = 64 * 1024
    private const val POSIX_PERM_MASK = 0b111_111_111
    private const val OWNER_RW = 0b110_000_000
    private const val OWNER_RWX = 0b111_000_000
    private const val DEFAULT_DIR_MODE = 0b111_101_101
    private const val S_IFMT = 0xF000
    private const val S_IFDIR = 0x4000
    private const val S_IFLNK = 0xA000
  }
}
