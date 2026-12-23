package me.yoganata.pocketchamber.runtime

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream

typealias DebExtractionStats = TarExtractionStats

/**
 * Extracts the `data.tar.xz` member of a Termux Debian package into a staging root. Only paths
 * under `data/data/com.termux/files/usr/` are materialized. Path traversal, absolute symlinks
 * outside the Termux prefix, relative symlink escapes, and writes through symlinked directories
 * are rejected. Symlinks and POSIX permission bits are preserved.
 */
class DebExtractor(
  fs: FileSystemOps = BionicFileSystemOps(),
) {
  private val tarExtractor = SafeTarExtractor(fs)
  private val mapper = DebEntryMapper()

  suspend fun extract(
    debFile: File,
    destinationRoot: File,
    onLog: (String) -> Unit = {},
  ): DebExtractionStats =
    withContext(Dispatchers.IO) {
      try {
        extractInternal(debFile, destinationRoot, onLog)
      } catch (e: IOException) {
        throw RuntimeFailure("extract", "Failed to extract ${debFile.name}: ${e.message}", cause = e)
      }
    }

  private suspend fun extractInternal(
    debFile: File,
    destinationRoot: File,
    onLog: (String) -> Unit,
  ): DebExtractionStats {
    val root = destinationRoot.canonicalFile
    if (!root.isDirectory) {
      throw RuntimeFailure("extract", "Extraction root does not exist: ${root.absolutePath}")
    }
    var result: DebExtractionStats? = null

    FileInputStream(debFile).use { fileInput ->
      val input = BufferedInputStream(fileInput, BUFFER_SIZE)
      val magic = ByteArray(AR_MAGIC.length)
      if (!readFullyOrEof(input, magic)) {
        throw RuntimeFailure("extract", "${debFile.name} is not a valid ar archive")
      }
      if (String(magic, Charsets.US_ASCII) != AR_MAGIC) {
        throw RuntimeFailure("extract", "${debFile.name} is not a valid ar archive")
      }

      while (true) {
        val header = ByteArray(AR_HEADER_SIZE)
        if (!readFullyOrEof(input, header)) break
        if (header[58] != 0x60.toByte() || header[59] != '\n'.code.toByte()) {
          throw RuntimeFailure("extract", "Malformed ar header in ${debFile.name}")
        }
        val memberName = String(header, 0, 16, Charsets.US_ASCII).trim().trimEnd('/')
        val sizeText = String(header, 48, 10, Charsets.US_ASCII).trim()
        val memberSize = sizeText.toLongOrNull()
          ?: throw RuntimeFailure("extract", "Invalid ar member size '$sizeText' in ${debFile.name}")
        if (memberSize < 0) {
          throw RuntimeFailure("extract", "Negative ar member size in ${debFile.name}")
        }

        if (memberName == DATA_MEMBER) {
          val compressed = BoundedInputStream(input, memberSize)
          XZCompressorInputStream(compressed).use { xz ->
            TarArchiveInputStream(xz).use { tar ->
              result = tarExtractor.extract(tar, root, mapper, onLog = onLog)
            }
          }
          break
        } else {
          skipExact(input, memberSize)
        }
        if (memberSize % 2L == 1L) skipExact(input, 1)
      }
    }

    val extracted = result
      ?: throw RuntimeFailure("extract", "No $DATA_MEMBER member in ${debFile.name}")
    return extracted
  }

  private fun readFullyOrEof(input: InputStream, buffer: ByteArray): Boolean {
    var offset = 0
    while (offset < buffer.size) {
      val read = try {
        input.read(buffer, offset, buffer.size - offset)
      } catch (e: IOException) {
        throw RuntimeFailure("extract", "I/O error while reading deb archive: ${e.message}", cause = e)
      }
      if (read < 0) {
        if (offset == 0) return false
        throw RuntimeFailure("extract", "Truncated deb archive")
      }
      offset += read
    }
    return true
  }

  private fun skipExact(input: InputStream, count: Long) {
    var remaining = count
    val scratch = ByteArray(8192)
    while (remaining > 0) {
      val read = try {
        input.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
      } catch (e: IOException) {
        throw RuntimeFailure("extract", "I/O error while skipping deb member: ${e.message}", cause = e)
      }
      if (read < 0) throw RuntimeFailure("extract", "Truncated deb archive while skipping member")
      remaining -= read
    }
  }

  private class DebEntryMapper : TarEntryMapper {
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
      if (name == TermuxPackages.ARCHIVE_PREFIX.trimEnd('/')) return null
      if (!name.startsWith(TermuxPackages.ARCHIVE_PREFIX)) return null
      val relative = name.removePrefix(TermuxPackages.ARCHIVE_PREFIX)
      val clean = relative.split('/').filter { it.isNotEmpty() && it != "." }.joinToString("/")
      return clean.ifEmpty { null }
    }

    override fun confinementRoot(relativePath: String): String = ""

    override fun mapAbsoluteLinkTarget(relativePath: String, rawTarget: String): String {
      if (rawTarget != TermuxPackages.TERMUX_PREFIX && !rawTarget.startsWith(TermuxPackages.TERMUX_PREFIX + "/")) {
        throw RuntimeFailure("extract", "Blocked absolute symlink outside Termux prefix: $relativePath -> $rawTarget")
      }
      val rawTargetRelative = rawTarget.removePrefix(TermuxPackages.TERMUX_PREFIX).trimStart('/')
      val parts = rawTargetRelative.split('/').filter { it.isNotEmpty() && it != "." }
      if (parts.any { it == ".." }) {
        throw RuntimeFailure("extract", "Blocked absolute symlink target: $relativePath -> $rawTarget")
      }
      return parts.joinToString("/")
    }

    override fun mapHardlinkTarget(relativePath: String, rawLinkName: String): String {
      if (rawLinkName.contains('\u0000') || rawLinkName.startsWith("/")) {
        throw RuntimeFailure("extract", "Blocked hardlink target: $rawLinkName")
      }
      var name = rawLinkName
      while (name.startsWith("./")) name = name.substring(2)
      name = name.trimEnd('/')
      if (name.split('/').any { it == ".." }) {
        throw RuntimeFailure("extract", "Blocked hardlink traversal: $rawLinkName")
      }
      if (!name.startsWith(TermuxPackages.ARCHIVE_PREFIX)) {
        throw RuntimeFailure("extract", "Unsupported hardlink outside Termux prefix: $rawLinkName")
      }
      return name.removePrefix(TermuxPackages.ARCHIVE_PREFIX)
    }
  }

  private class BoundedInputStream(
    private val source: InputStream,
    private var remaining: Long,
  ) : InputStream() {
    override fun read(): Int {
      if (remaining <= 0) return -1
      val value = source.read()
      if (value >= 0) remaining--
      return value
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
      if (remaining <= 0) return -1
      if (len == 0) return 0
      val allowed = minOf(len.toLong(), remaining).toInt()
      val read = source.read(b, off, allowed)
      if (read > 0) remaining -= read
      return read
    }

    override fun close() {
      // The owning FileInputStream closes the underlying archive stream.
    }
  }

  companion object {
    private const val AR_MAGIC = "!<arch>\n"
    private const val AR_HEADER_SIZE = 60
    private const val DATA_MEMBER = "data.tar.xz"
    private const val BUFFER_SIZE = 64 * 1024
  }
}
