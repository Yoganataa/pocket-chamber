package me.yoganata.pocketchamber.runtime

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** Contract and structural validation for custom runtime bundles (usr/ + openchamber/). */
object CustomRuntimeBundle {
  const val ARCHIVE_FILE_NAME = "runtime.tar.xz"

  private val REQUIRED_FILES = listOf(
    "usr/bin/node" to true,
    "usr/bin/opencode" to true,
    "usr/bin/sh" to true,
    "usr/lib/node_modules/npm/bin/npm-cli.js" to false,
    "usr/lib/libc++_shared.so" to false,
    "usr/etc/tls/cert.pem" to false,
    "openchamber/node_modules/@openchamber/web/build/bin/cli.js" to false,
  )

  fun validate(root: File) {
    val problem = problem(root) ?: return
    throw RuntimeFailure(
      "verify",
      "Custom runtime bundle is missing or has an invalid required file: $problem",
      "Bundle tar.xz must contain complete usr/ and openchamber/ trees with executable " +
        "usr/bin/node, usr/bin/opencode and usr/bin/sh.",
    )
  }

  fun isValid(root: File): Boolean = problem(root) == null

  internal fun problem(root: File): String? {
    if (!isRealDirectory(File(root, "usr"))) return "usr/ directory"
    if (!isRealDirectory(File(root, "openchamber"))) return "openchamber/ directory"
    val canonicalRoot = try {
      root.canonicalFile
    } catch (e: java.io.IOException) {
      return "runtime root (${e.message})"
    }
    val rootPrefix = canonicalRoot.path + File.separator
    for ((relative, needsExecute) in REQUIRED_FILES) {
      val file = File(root, relative)
      if (!file.isFile || file.length() <= 0L) return relative
      val canonical = try {
        file.canonicalFile
      } catch (e: java.io.IOException) {
        return "$relative (${e.message})"
      }
      if (!canonical.path.startsWith(rootPrefix)) return "$relative (escapes runtime root)"
      if (needsExecute && !file.canExecute()) return "$relative (not executable)"
    }
    return null
  }

  private fun isRealDirectory(file: File): Boolean =
    Files.isDirectory(file.toPath(), LinkOption.NOFOLLOW_LINKS)
}
