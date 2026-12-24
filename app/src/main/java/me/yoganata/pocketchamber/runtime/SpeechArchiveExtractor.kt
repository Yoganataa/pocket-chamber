package me.yoganata.pocketchamber.runtime

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream

/**
 * Safely extracts an npm package tarball whose entries live under `package/`. The destination is
 * the package directory itself, so links cannot escape it. Archive entries with any other top
 * level, absolute names, `..` traversal, or unconfined links are rejected.
 */
class SpeechArchiveExtractor(
  fs: FileSystemOps = BionicFileSystemOps(),
) {
  private val tarExtractor = SafeTarExtractor(fs)

  suspend fun extract(
    archive: File,
    destinationRoot: File,
    maxBytes: Long = MAX_EXTRACTED_BYTES,
  ): TarExtractionStats =
    withContext(Dispatchers.IO) {
      try {
        extractInternal(archive, destinationRoot, maxBytes)
      } catch (e: IOException) {
        throw RuntimeFailure("extract", "Failed to extract ${archive.name}: ${e.message}", cause = e)
      }
    }

  private suspend fun extractInternal(
    archive: File,
    destinationRoot: File,
    maxBytes: Long,
  ): TarExtractionStats {
    val root = destinationRoot.canonicalFile
    if (!root.isDirectory) {
      throw RuntimeFailure("extract", "Extraction root does not exist: ${root.absolutePath}")
    }
    var result: TarExtractionStats? = null
    FileInputStream(archive).use { fileInput ->
      BufferedInputStream(fileInput, BUFFER_SIZE).use { buffered ->
        GzipCompressorInputStream(buffered).use { gzip ->
          TarArchiveInputStream(gzip).use { tar ->
            result = tarExtractor.extract(
              tar = tar,
              destinationRoot = root,
              mapper = PackageMapper,
              maxBytes = maxBytes,
            )
          }
        }
      }
    }
    return result ?: throw RuntimeFailure("extract", "Speech package ${archive.name} contained no entries.")
  }

  private object PackageMapper : TarEntryMapper {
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
      if (name == "package") return null
      if (!name.startsWith("package/")) {
        throw RuntimeFailure("extract", "Speech package entry must be under package/: $rawName")
      }
      val relative = name.removePrefix("package/")
      val segments = relative.split('/')
      if (segments.any { it == ".." }) {
        throw RuntimeFailure("extract", "Blocked path traversal archive entry: $rawName")
      }
      val clean = segments.filter { it.isNotEmpty() && it != "." }.joinToString("/")
      return clean.ifEmpty { null }
    }

    override fun confinementRoot(relativePath: String): String = ""

    override fun mapAbsoluteLinkTarget(relativePath: String, rawTarget: String): String {
      throw RuntimeFailure(
        "extract",
        "Absolute symlink not allowed in speech package: $relativePath -> $rawTarget",
      )
    }

    override fun mapHardlinkTarget(relativePath: String, rawLinkName: String): String {
      if (rawLinkName.contains('\u0000') || rawLinkName.startsWith("/")) {
        throw RuntimeFailure("extract", "Blocked hardlink target: $rawLinkName")
      }
      var name = rawLinkName
      while (name.startsWith("./")) name = name.substring(2)
      name = name.trimEnd('/')
      if (!name.startsWith("package/")) {
        throw RuntimeFailure("extract", "Unsupported hardlink outside package/: $rawLinkName")
      }
      val relative = name.removePrefix("package/")
      val segments = relative.split('/')
      if (relative.isEmpty() || segments.any { it == ".." }) {
        throw RuntimeFailure("extract", "Blocked hardlink target: $rawLinkName")
      }
      val clean = segments.filter { it.isNotEmpty() && it != "." }.joinToString("/")
      if (clean.isEmpty()) {
        throw RuntimeFailure("extract", "Blocked hardlink target: $rawLinkName")
      }
      return clean
    }
  }

  companion object {
    private const val BUFFER_SIZE = 64 * 1024
    const val MAX_EXTRACTED_BYTES: Long = 64L * 1024 * 1024
  }
}
