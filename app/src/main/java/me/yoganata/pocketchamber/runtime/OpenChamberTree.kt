package me.yoganata.pocketchamber.runtime

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import org.json.JSONException
import org.json.JSONObject

data class OpenChamberTreeCapabilities(
  val packageDir: File,
  val version: String,
  val cliEntry: File,
  val openCodeServerEntry: File,
  val openCodeServerManifest: File,
  val openCodeVersion: String,
  val nodePtyPrebuild: File,
  val openCodePtyBinary: File,
)

/**
 * Capability checks for an installed OpenChamber tree. Validation follows package metadata and
 * Node resolution instead of pinning paths to one OpenChamber release layout.
 */
object OpenChamberTree {
  private const val PACKAGE_NAME = OpenChamberUpdateManifestParser.PACKAGE_NAME
  private const val MAX_SEARCH_DEPTH = 8

  fun capabilities(root: File): OpenChamberTreeCapabilities? =
    inspect(root).capabilities

  fun problem(root: File): String? =
    inspect(root).problem

  fun isValid(root: File): Boolean = problem(root) == null

  fun require(root: File): OpenChamberTreeCapabilities =
    inspect(root).capabilities ?: throw RuntimeFailure(
      "verify",
      "OpenChamber tree is missing or has an invalid required component: ${inspect(root).problem}",
      "Reinstall or switch to a complete OpenChamber version.",
    )

  fun removeShadowedNodePty(root: File) {
    for (shadow in findNestedNodePtyDirs(root)) {
      try {
        FileTrees.deleteTree(shadow)
      } catch (e: IOException) {
        throw RuntimeFailure(
          "verify",
          "Unable to remove nested node-pty shadow ${shadow.absolutePath}: ${e.message}",
          "Free storage and retry the install.",
          e,
        )
      }
    }
  }

  internal fun findBundledOpenCodeManifest(root: File): File? {
    val packageDir = File(root, "node_modules/$PACKAGE_NAME")
    if (!isRealDirectory(packageDir)) return null
    return findOpenCodeServer(packageDir)?.second
  }

  internal fun readBundledOpenCodeVersion(root: File): String? {
    val manifest = findBundledOpenCodeManifest(root) ?: return null
    return try {
      readOpenCodeVersion(manifest)
    } catch (_: RuntimeFailure) {
      null
    }
  }

  private data class Inspection(
    val capabilities: OpenChamberTreeCapabilities?,
    val problem: String?,
  )

  private fun inspect(root: File): Inspection {
    if (!isRealDirectory(root)) return Inspection(null, "openchamber directory")
    val canonicalRoot = canonicalOrNull(root) ?: return Inspection(null, "openchamber root")
    val rootPrefix = canonicalRoot.path + File.separator

    val packageDir = File(root, "node_modules/$PACKAGE_NAME")
    if (!isRealDirectory(packageDir)) return Inspection(null, "node_modules/$PACKAGE_NAME")
    val packageJson = File(packageDir, "package.json")
    safeFileProblem(canonicalRoot, rootPrefix, packageJson, "node_modules/$PACKAGE_NAME/package.json")?.let {
      return Inspection(null, it)
    }
    val packageObject = parseJsonObject(packageJson)
      ?: return Inspection(null, "node_modules/$PACKAGE_NAME/package.json (invalid JSON)")
    if (packageObject.optString("name") != PACKAGE_NAME) {
      return Inspection(null, "node_modules/$PACKAGE_NAME/package.json (unexpected package name)")
    }
    val rawVersion = packageObject.optString("version").trim()
    val version = SemanticVersion.parse(rawVersion)?.toString()
      ?: return Inspection(null, "node_modules/$PACKAGE_NAME/package.json (invalid version)")

    val cliEntry = resolveCliEntry(packageDir, packageObject)
      ?: return Inspection(null, "node_modules/$PACKAGE_NAME/${defaultCliPath(packageObject)}")
    val canonicalPackage = canonicalOrNull(packageDir) ?: return Inspection(null, "node_modules/$PACKAGE_NAME")
    val packagePrefix = canonicalPackage.path + File.separator
    safeFileProblem(canonicalRoot, packagePrefix, cliEntry, "OpenChamber CLI entrypoint")?.let {
      return Inspection(null, it)
    }

    val server = findOpenCodeServer(packageDir)
      ?: return Inspection(null, "bundled OpenCode server (serve.mjs and assets/manifest.json)")
    val serverEntry = server.first
    val serverManifest = server.second
    safeFileProblem(canonicalRoot, rootPrefix, serverEntry, relativeTo(root, serverEntry))?.let {
      return Inspection(null, it)
    }
    safeFileProblem(canonicalRoot, rootPrefix, serverManifest, relativeTo(root, serverManifest))?.let {
      return Inspection(null, it)
    }
    val openCodeVersion = try {
      readOpenCodeVersion(serverManifest)
    } catch (e: RuntimeFailure) {
      return Inspection(null, "${relativeTo(root, serverManifest)} (${e.message})")
    }

    resolveNodeModuleFile(root, packageDir, "@opencode/pty/package.json")
      ?: return Inspection(null, "node_modules/@opencode/pty/package.json")
    val openCodePtyBinary = resolveNodeModuleFile(
      root,
      packageDir,
      "@opencode/pty-android-arm64/bin/opencode-pty",
    ) ?: return Inspection(null, "node_modules/@opencode/pty-android-arm64/bin/opencode-pty")
    safeFileProblem(
      canonicalRoot,
      rootPrefix,
      openCodePtyBinary,
      relativeTo(root, openCodePtyBinary),
      needsExecute = true,
    )?.let { return Inspection(null, it) }

    resolveNodeModuleFile(root, packageDir, "@lydell/node-pty/package.json")
      ?: return Inspection(null, "node_modules/@lydell/node-pty/package.json")
    val nodePtyShim = resolveNodeModuleFile(root, packageDir, "@lydell/node-pty-android-arm64/index.js")
      ?: return Inspection(null, "node_modules/@lydell/node-pty-android-arm64/index.js")
    safeFileProblem(
      canonicalRoot,
      rootPrefix,
      nodePtyShim,
      relativeTo(root, nodePtyShim),
    )?.let { return Inspection(null, it) }

    val nodePtyPackage = File(root, "node_modules/node-pty/package.json")
    safeFileProblem(
      canonicalRoot,
      rootPrefix,
      nodePtyPackage,
      "node_modules/node-pty/package.json",
    )?.let { return Inspection(null, it) }
    val nodePtyPrebuild = File(root, "node_modules/node-pty/prebuilds/android-arm64/pty.node")
    safeFileProblem(
      canonicalRoot,
      rootPrefix,
      nodePtyPrebuild,
      "node_modules/node-pty/prebuilds/android-arm64/pty.node",
    )?.let { return Inspection(null, it) }

    findNestedNodePtyDirs(root).firstOrNull()?.let { shadow ->
      return Inspection(
        null,
        "${relativeTo(root, shadow)} (shadows the Android node-pty package)",
      )
    }

    return Inspection(
      capabilities = OpenChamberTreeCapabilities(
        packageDir = packageDir,
        version = version,
        cliEntry = cliEntry,
        openCodeServerEntry = serverEntry,
        openCodeServerManifest = serverManifest,
        openCodeVersion = openCodeVersion,
        nodePtyPrebuild = nodePtyPrebuild,
        openCodePtyBinary = openCodePtyBinary,
      ),
      problem = null,
    )
  }

  private fun resolveCliEntry(packageDir: File, packageObject: JSONObject): File? {
    val candidate = File(packageDir, defaultCliPath(packageObject))
    val canonicalPackage = canonicalOrNull(packageDir) ?: return null
    val canonicalCandidate = canonicalOrNull(candidate) ?: return null
    if (!canonicalCandidate.path.startsWith(canonicalPackage.path + File.separator)) return null
    if (!canonicalCandidate.isFile || canonicalCandidate.length() <= 0L) return null
    return candidate
  }

  private fun defaultCliPath(packageObject: JSONObject): String {
    val bin = packageObject.opt("bin")
    val raw = when {
      bin is String -> bin
      bin is JSONObject -> bin.optString("openchamber")
      else -> ""
    }.trim()
    return raw.ifEmpty { "build/bin/cli.js" }.removePrefix("./")
  }

  private fun findOpenCodeServer(packageDir: File): Pair<File, File>? {
    val candidate = File(packageDir, "build/opencode-server")
    serverFilesIfPresent(candidate)?.let { return it }
    val packagePath = canonicalOrNull(packageDir)?.toPath() ?: return null
    return try {
      Files.walk(packagePath, 5).use { stream ->
        stream.filter { path ->
          Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) && path.fileName?.toString() == "opencode-server"
        }.map { path -> serverFilesIfPresent(path.toFile()) }
          .filter { it != null }
          .map { it!! }
          .findFirst()
          .orElse(null)
      }
    } catch (_: IOException) {
      null
    }
  }

  private fun serverFilesIfPresent(dir: File): Pair<File, File>? {
    if (!isRealDirectory(dir)) return null
    val entry = File(dir, "serve.mjs")
    val manifest = File(dir, "assets/manifest.json")
    if (!entry.isFile || entry.length() <= 0L) return null
    if (!manifest.isFile || manifest.length() <= 0L) return null
    return entry to manifest
  }

  private fun readOpenCodeVersion(manifest: File): String {
    val json = try {
      JSONObject(manifest.readText())
    } catch (e: JSONException) {
      throw RuntimeFailure("verify", "bundled OpenCode manifest is invalid JSON: ${e.message}", cause = e)
    } catch (e: IOException) {
      throw RuntimeFailure("verify", "Unable to read bundled OpenCode manifest: ${e.message}", cause = e)
    }
    val version = json.optString("version").trim()
    val parsed = SemanticVersion.parse(version)
      ?: throw RuntimeFailure("verify", "bundled OpenCode manifest has an invalid version '$version'.")
    return parsed.toString()
  }

  private fun resolveNodeModuleFile(root: File, packageDir: File, relative: String): File? {
    val candidates = listOf(
      File(packageDir, "node_modules/$relative"),
      File(root, "node_modules/$relative"),
    )
    for (candidate in candidates) {
      val canonicalRoot = canonicalOrNull(root) ?: continue
      val canonical = canonicalOrNull(candidate) ?: continue
      if (!canonical.path.startsWith(canonicalRoot.path + File.separator)) continue
      if (canonical.isFile && canonical.length() > 0L) return candidate
    }
    return null
  }

  private fun safeFileProblem(
    canonicalRoot: File,
    allowedPrefix: String,
    file: File,
    label: String,
    needsExecute: Boolean = false,
  ): String? {
    val canonical = canonicalOrNull(file) ?: return label
    if (!canonical.path.startsWith(allowedPrefix)) return "$label (escapes runtime root)"
    if (!canonical.isFile || canonical.length() <= 0L) return label
    if (needsExecute && !canonical.canExecute()) return "$label (not executable)"
    return null
  }

  private fun findNestedNodePtyDirs(root: File): List<File> {
    val rootNodeModules = try {
      File(root, "node_modules").canonicalFile
    } catch (_: IOException) {
      File(root, "node_modules")
    }
    val found = ArrayList<File>()
    val queue = ArrayDeque<Pair<File, Int>>()
    queue.add(root to 0)
    while (queue.isNotEmpty()) {
      val (dir, depth) = queue.removeFirst()
      if (depth > MAX_SEARCH_DEPTH) continue
      val children = try {
        dir.listFiles()
      } catch (_: SecurityException) {
        null
      } ?: continue
      for (child in children) {
        if (!isRealDirectory(child)) continue
        if (dir.name == "node_modules" && child.name == "node-pty") {
          val isRootPackage = try {
            dir.canonicalFile == rootNodeModules
          } catch (_: IOException) {
            false
          }
          if (!isRootPackage) found.add(child)
          continue
        }
        if (child.name == "node_modules") {
          if (depth < MAX_SEARCH_DEPTH) queue.add(child to depth + 1)
          continue
        }
        if (dir == root || dir.name == "node_modules" || depth < MAX_SEARCH_DEPTH) {
          if (depth < MAX_SEARCH_DEPTH) queue.add(child to depth + 1)
        }
      }
    }
    return found
  }

  private fun relativeTo(root: File, file: File): String = try {
    file.canonicalFile.relativeTo(root.canonicalFile).invariantSeparatorsPath
  } catch (_: IOException) {
    file.name
  } catch (_: IllegalArgumentException) {
    file.name
  }

  private fun parseJsonObject(file: File): JSONObject? =
    try {
      JSONObject(file.readText())
    } catch (_: JSONException) {
      null
    } catch (_: IOException) {
      null
    }

  private fun canonicalOrNull(file: File): File? =
    try {
      if (!Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) null else file.canonicalFile
    } catch (_: IOException) {
      null
    }

  private fun isRealDirectory(file: File): Boolean =
    Files.isDirectory(file.toPath(), LinkOption.NOFOLLOW_LINKS)
}
