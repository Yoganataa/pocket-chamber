package me.yoganata.pocketchamber.runtime

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** Contract and structural validation for custom runtime bundles (usr/ + openchamber/). */
object CustomRuntimeBundle {
  const val ARCHIVE_FILE_NAME = "runtime.tar.xz"

  private val USR_REQUIRED_FILES = listOf(
    "usr/bin/node" to true,
    "usr/bin/rg" to true,
    "usr/bin/sh" to true,
    "usr/lib/node_modules/npm/bin/npm-cli.js" to false,
    "usr/lib/libc++_shared.so" to false,
    "usr/etc/tls/cert.pem" to false,
  )

  fun validate(root: File) {
    val problem = problem(root) ?: return
    throw RuntimeFailure(
      "verify",
      "Custom runtime bundle is missing or has an invalid required file: $problem",
      "Bundle tar.xz must contain complete usr/ and openchamber/ trees with an executable " +
        "Node.js runtime, the OpenChamber CLI, its bundled OpenCode server, and working Android " +
        "arm64 terminal adapters and node-pty prebuild.",
    )
  }

  fun isValid(root: File): Boolean = problem(root) == null

  internal fun problem(root: File): String? {
    if (!isRealDirectory(File(root, "usr"))) return "usr/ directory"
    if (!isRealDirectory(File(root, "openchamber"))) return "openchamber/ directory"
    treeProblem(root, USR_REQUIRED_FILES)?.let { return it }
    return openChamberTreeProblem(File(root, "openchamber"))?.let { problem ->
      if (problem.startsWith("openchamber")) problem else "openchamber/$problem"
    }
  }

  internal fun openChamberTreeProblem(openChamberRoot: File): String? =
    OpenChamberTree.problem(openChamberRoot)

  /**
   * Nested `node_modules/node-pty` packages (for example under @openchamber/web) shadow the root
   * Android arm64 fork at runtime. Remove every nested copy while keeping the root package.
   */
  internal fun removeShadowedNodePty(openChamberRoot: File) {
    OpenChamberTree.removeShadowedNodePty(openChamberRoot)
  }

  private fun treeProblem(root: File, requiredFiles: List<Pair<String, Boolean>>): String? {
    val canonicalRoot = try {
      root.canonicalFile
    } catch (e: java.io.IOException) {
      return "runtime root (${e.message})"
    }
    val rootPrefix = canonicalRoot.path + File.separator
    for ((relative, needsExecute) in requiredFiles) {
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
