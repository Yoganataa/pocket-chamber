package me.yoganata.pocketchamber.runtime

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream

/**
 * Safely extracts a custom runtime bundle: an xz-compressed tar archive containing exactly the
 * top-level trees `usr/` and `openchamber/`. Links must stay inside their own tree; absolute
 * symlink targets under the Termux prefix are rewritten relative to `usr/`.
 */
open class RuntimeBundleExtractor(
  fs: FileSystemOps = BionicFileSystemOps(),
) {
  private val tarExtractor = SafeTarExtractor(fs)

  open suspend fun extract(
    bundleFile: File,
    destinationRoot: File,
    maxBytes: Long = Long.MAX_VALUE,
    onLog: (String) -> Unit = {},
  ): TarExtractionStats =
    withContext(Dispatchers.IO) {
      try {
        extractInternal(bundleFile, destinationRoot, maxBytes, onLog)
      } catch (e: IOException) {
        throw RuntimeFailure("extract", "Failed to extract ${bundleFile.name}: ${e.message}", cause = e)
      }
    }

  private suspend fun extractInternal(
    bundleFile: File,
    destinationRoot: File,
    maxBytes: Long,
    onLog: (String) -> Unit,
  ): TarExtractionStats {
    val root = destinationRoot.canonicalFile
    if (!root.isDirectory) {
      throw RuntimeFailure("extract", "Extraction root does not exist: ${root.absolutePath}")
    }
    var result: TarExtractionStats? = null
    FileInputStream(bundleFile).use { fileInput ->
      BufferedInputStream(fileInput, BUFFER_SIZE).use { input ->
        XZCompressorInputStream(input).use { xz ->
          TarArchiveInputStream(xz).use { tar ->
            result = tarExtractor.extract(
              tar = tar,
              destinationRoot = root,
              mapper = CustomBundleMapper,
              maxBytes = maxBytes,
              onLog = onLog,
            )
          }
        }
      }
    }
    return result ?: throw RuntimeFailure("extract", "Custom runtime bundle contained no entries.")
  }

  private object CustomBundleMapper : TarEntryMapper {
    override fun mapEntryPath(rawName: String): String? {
      if (rawName.contains('\u0000')) {
        throw RuntimeFailure("extract", "NUL byte in archive entry name")
      }
      if (rawName.startsWith("/")) {
        throw RuntimeFailure("extract", "Absolute archive entry blocked: $rawName")
      }
      var name = rawName
      while (name.startsWith("./")) name = name.substring(2)
      name = name.trimEnd('/')
      if (name.isEmpty() || name == ".") return null
      val segments = name.split('/')
      if (segments.any { it == ".." }) {
        throw RuntimeFailure("extract", "Blocked path traversal archive entry: $rawName")
      }
      val clean = segments.filter { it.isNotEmpty() && it != "." }.joinToString("/")
      if (clean.isEmpty()) return null
      val top = clean.substringBefore('/')
      if (top != "usr" && top != "openchamber") {
        throw RuntimeFailure("extract", "Custom bundle entries must be under usr/ or openchamber/: $rawName")
      }
      return clean
    }

    override fun confinementRoot(relativePath: String): String = relativePath.substringBefore('/')

    override fun mapAbsoluteLinkTarget(relativePath: String, rawTarget: String): String {
      if (relativePath.substringBefore('/') != "usr") {
        throw RuntimeFailure("extract", "Blocked absolute symlink outside usr/ tree: $relativePath -> $rawTarget")
      }
      if (rawTarget != TermuxPackages.TERMUX_PREFIX && !rawTarget.startsWith(TermuxPackages.TERMUX_PREFIX + "/")) {
        throw RuntimeFailure("extract", "Blocked absolute symlink outside Termux prefix: $relativePath -> $rawTarget")
      }
      val suffix = rawTarget.removePrefix(TermuxPackages.TERMUX_PREFIX).trimStart('/')
      val parts = suffix.split('/').filter { it.isNotEmpty() && it != "." }
      if (parts.any { it == ".." }) {
        throw RuntimeFailure("extract", "Blocked absolute symlink target: $relativePath -> $rawTarget")
      }
      return (listOf("usr") + parts).joinToString("/")
    }

    override fun mapHardlinkTarget(relativePath: String, rawLinkName: String): String {
      if (rawLinkName.contains('\u0000') || rawLinkName.startsWith("/")) {
        throw RuntimeFailure("extract", "Blocked hardlink target: $rawLinkName")
      }
      var name = rawLinkName
      while (name.startsWith("./")) name = name.substring(2)
      name = name.trimEnd('/')
      if (name.isEmpty() || name == ".") {
        throw RuntimeFailure("extract", "Blocked hardlink target: $rawLinkName")
      }
      if (name.split('/').any { it == ".." }) {
        throw RuntimeFailure("extract", "Blocked hardlink traversal: $rawLinkName")
      }
      val clean = name.split('/').filter { it.isNotEmpty() && it != "." }.joinToString("/")
      val termuxArchivePrefix = TermuxPackages.ARCHIVE_PREFIX
      val termuxArchiveRoot = termuxArchivePrefix.trimEnd('/')
      val target = when {
        clean == "usr" || clean.startsWith("usr/") ||
          clean == "openchamber" || clean.startsWith("openchamber/") -> clean
        clean == termuxArchiveRoot -> "usr"
        clean.startsWith(termuxArchivePrefix) -> "usr/" + clean.removePrefix(termuxArchivePrefix)
        else -> throw RuntimeFailure(
          "extract",
          "Unsupported hardlink outside usr/ or openchamber/: $rawLinkName",
        )
      }
      val destinationTop = relativePath.substringBefore('/')
      val targetTop = target.substringBefore('/')
      if (destinationTop != targetTop) {
        throw RuntimeFailure("extract", "Blocked cross-tree hardlink: $relativePath -> $rawLinkName")
      }
      return target
    }
  }

  companion object {
    private const val BUFFER_SIZE = 64 * 1024
  }
}
