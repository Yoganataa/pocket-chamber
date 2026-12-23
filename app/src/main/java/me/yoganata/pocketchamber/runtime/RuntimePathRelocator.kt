package me.yoganata.pocketchamber.runtime

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * Termux binaries are compiled with the prefix `/data/data/com.termux/files/usr`. ELF files keep
 * working because we set LD_LIBRARY_PATH and other environment variables, but bundled JavaScript
 * (OpenCode) and shell launchers contain absolute prefix imports/paths. Those text assets are
 * rewritten to the app's real runtime directory before the staged tree is committed.
 */
object RuntimePathRelocator {
  private val SOURCE_PREFIX = TermuxPackages.TERMUX_PREFIX.toByteArray(Charsets.US_ASCII)
  private const val MAX_TEXT_FILE_BYTES = 32L * 1024 * 1024
  private const val BINARY_SNIFF_BYTES = 8192

  fun relocate(usrDir: File, replacementPath: String, onLog: (String) -> Unit = {}): Int {
    if (!replacementPath.startsWith("/") || replacementPath.any { it.code !in 32..126 }) {
      throw RuntimeFailure("relocate", "Unsupported runtime path for relocation: $replacementPath")
    }
    val replacement = replacementPath.toByteArray(Charsets.US_ASCII)
    val rootPath = usrDir.toPath()
    var patched = 0
    try {
      Files.walkFileTree(
        rootPath,
        object : SimpleFileVisitor<Path>() {
          override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            if (!attrs.isRegularFile) return FileVisitResult.CONTINUE
            val relative = rootPath.relativize(file).toString().replace(File.separatorChar, '/')
            if (!shouldPatch(relative)) return FileVisitResult.CONTINUE
            if (attrs.size() == 0L || attrs.size() > MAX_TEXT_FILE_BYTES) return FileVisitResult.CONTINUE
            if (patchFile(file.toFile(), replacement)) patched++
            return FileVisitResult.CONTINUE
          }
        },
      )
    } catch (e: IOException) {
      throw RuntimeFailure("relocate", "Failed to relocate runtime paths: ${e.message}", cause = e)
    }
    onLog("Patched $patched files under ${usrDir.absolutePath}")
    return patched
  }

  internal fun shouldPatch(relativePath: String): Boolean {
    if (
      relativePath.startsWith("lib/opencode/") ||
      relativePath.startsWith("lib/node_modules/npm/") ||
      relativePath.startsWith("bin/") ||
      relativePath.startsWith("libexec/git-core/")
    ) {
      return true
    }
    val lower = relativePath.lowercase()
    return lower.endsWith(".js") ||
      lower.endsWith(".mjs") ||
      lower.endsWith(".cjs") ||
      lower.endsWith(".json") ||
      lower.endsWith(".toml") ||
      lower.endsWith(".sh") ||
      lower.endsWith(".bash")
  }

  private fun patchFile(file: File, replacement: ByteArray): Boolean {
    if (looksBinary(file)) return false
    val source = file.readBytes()
    val replaced = replaceBytes(source, SOURCE_PREFIX, replacement) ?: return false
    FileOutputStream(file).use { output -> output.write(replaced) }
    return true
  }

  private fun looksBinary(file: File): Boolean {
    val head = ByteArray(BINARY_SNIFF_BYTES)
    var count = 0
    FileInputStream(file).use { input ->
      while (count < head.size) {
        val read = input.read(head, count, head.size - count)
        if (read < 0) break
        count += read
      }
    }
    for (index in 0 until count) {
      if (head[index] == 0.toByte()) return true
    }
    return false
  }

  internal fun replaceBytes(source: ByteArray, target: ByteArray, replacement: ByteArray): ByteArray? {
    if (target.isEmpty()) return null
    var index = indexOf(source, target, 0)
    if (index < 0) return null
    val output = ByteArrayOutputStream(source.size + replacement.size)
    var cursor = 0
    while (index >= 0) {
      output.write(source, cursor, index - cursor)
      output.write(replacement)
      cursor = index + target.size
      index = indexOf(source, target, cursor)
    }
    output.write(source, cursor, source.size - cursor)
    return output.toByteArray()
  }

  private fun indexOf(data: ByteArray, target: ByteArray, fromIndex: Int): Int {
    if (target.isEmpty()) return fromIndex
    val lastStart = data.size - target.size
    var start = fromIndex
    while (start <= lastStart) {
      var matched = true
      for (offset in target.indices) {
        if (data[start + offset] != target[offset]) {
          matched = false
          break
        }
      }
      if (matched) return start
      start++
    }
    return -1
  }
}
