package me.yoganata.pocketchamber.runtime

import android.content.Context
import android.os.StatFs
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class RuntimeInstaller(
  private val context: Context,
  val layout: RuntimeLayout,
  private val downloader: HttpDownloader = HttpDownloader(),
  private val extractor: DebExtractor = DebExtractor(),
  private val customExtractor: RuntimeBundleExtractor = RuntimeBundleExtractor(),
  private val availableBytes: () -> Long = { StatFs(layout.filesRoot.absolutePath).availableBytes },
) {
  fun isTermuxInstalled(): Boolean {
    if (!layout.termuxMarker.isFile) return false
    if (readMarker(layout.termuxMarker) != TermuxPackages.RUNTIME_ID) return false
    return layout.nodeBinary.isFile &&
      layout.opencodeBinary.isFile &&
      layout.npmCli.isFile &&
      layout.certFile.isFile &&
      File(layout.usrDir, "lib/libc++_shared.so").isFile
  }

  fun isOpenChamberInstalled(lockSha256: String): Boolean {
    if (!layout.openChamberMarker.isFile) return false
    if (readMarker(layout.openChamberMarker) != lockSha256) return false
    return layout.openChamberCli.isFile && File(layout.appDir, "node_modules").isDirectory
  }

  /** Cheap existence check used only for the initial UI state; the pipeline re-verifies markers. */
  fun isRuntimePresentQuick(): Boolean =
    (layout.termuxMarker.isFile &&
      layout.openChamberMarker.isFile &&
      layout.nodeBinary.isFile &&
      layout.opencodeBinary.isFile &&
      layout.openChamberCli.isFile &&
      File(layout.appDir, "node_modules").isDirectory) ||
      (layout.customMarker.isFile &&
        layout.nodeBinary.isFile &&
        layout.opencodeBinary.isFile &&
        layout.openChamberCli.isFile &&
        File(layout.appDir, "node_modules").isDirectory)

  fun isCustomRuntimeInstalled(): Boolean {
    if (!layout.customMarker.isFile) return false
    val sha = readMarker(layout.customMarker)
    if (HttpDownloader.sha256OrNull(sha) == null) return false
    return CustomRuntimeBundle.isValid(layout.runtimeDir)
  }

  /** Reads the bundled lockfile SHA-256 without writing into the installed app directory. */
  suspend fun bundledLockSha256(): String =
    withContext(Dispatchers.IO) {
      try {
        context.assets.open(ASSET_DIR + "package-lock.json").use(::sha256)
      } catch (e: IOException) {
        throw RuntimeFailure("assets", "Failed to read bundled package-lock.json: ${e.message}", cause = e)
      }
    }

  /** Bytes currently occupied by a previous Termux tree, needed while staging a replacement. */
  fun existingRuntimeBytes(): Long =
    if (layout.usrDir.isDirectory) FileTrees.sizeBytes(layout.usrDir) else 0L

  /** Bytes currently occupied by a previous OpenChamber tree, needed while staging a replacement. */
  fun existingOpenChamberBytes(): Long =
    if (File(layout.appDir, "node_modules").isDirectory) FileTrees.sizeBytes(layout.appDir) else 0L

  fun ensureFreeSpace(onLog: (String) -> Unit, extraBytes: Long = 0L) {
    layout.ensureBaseDirectories()
    require(extraBytes >= 0L) { "extraBytes must not be negative" }
    val required = StorageGuard.requiredBytes(
      downloadBytes = TermuxPackages.totalDownloadBytes,
      installedBytes = TermuxPackages.totalInstalledBytes,
    ) + extraBytes
    val available = availableBytes()
    val extraLabel = if (extraBytes > 0L) {
      " (includes ${FileTrees.formatMegabytes(extraBytes)} existing runtime kept until staged installs commit)"
    } else {
      ""
    }
    onLog(
      "[storage] Available ${FileTrees.formatMegabytes(available)} · " +
        "required ${FileTrees.formatMegabytes(required)} (downloads, extraction, OpenChamber, reserve)$extraLabel",
    )
    StorageGuard.requireSpace(available, required)
  }

  /**
   * Removes only reinstallable runtime pieces. Projects in workspaceDir, OpenChamber data in
   * dataDir, and home configuration are deliberately preserved.
   */
  fun prepareReinstall(onLog: (String) -> Unit) {
    try {
      layout.ensureBaseDirectories()
      FileTrees.deleteTree(layout.usrDir)
      FileTrees.deleteTree(layout.stagingDir)
      FileTrees.deleteTree(layout.usrBackupDir)
      FileTrees.deleteTree(layout.appDir)
      FileTrees.deleteTree(layout.appStagingDir)
      FileTrees.deleteTree(layout.appBackupDir)
      FileTrees.deleteTree(layout.customStagingDir)
      for (marker in listOf(layout.termuxMarker, layout.openChamberMarker, layout.customMarker)) {
        if (marker.exists() && !marker.delete()) {
          throw IOException("Unable to remove install marker ${marker.absolutePath}")
        }
      }
      FileTrees.clearDirectoryContents(layout.debCacheDir)
      FileTrees.clearDirectoryContents(layout.npmCacheDir)
      FileTrees.clearDirectoryContents(layout.customCacheDir)
      FileTrees.clearDirectoryContents(layout.tmpDir)
      onLog(
        "[install] Reinstall prepared; projects preserved in ${layout.workspaceDir.absolutePath}, " +
          "app data preserved in ${layout.dataDir.absolutePath}",
      )
    } catch (e: IOException) {
      throw RuntimeFailure(
        "storage",
        "Unable to prepare runtime reinstall: ${e.message ?: e::class.java.simpleName}",
        "Close running servers, free storage, and retry.",
        e,
      )
    }
  }

  suspend fun installTermux(
    onPackageDownload: (index: Int, total: Int, pkg: TermuxPackage) -> Unit,
    onDownloadBytes: (done: Long, total: Long) -> Unit,
    onExtractStart: (index: Int, total: Int, pkg: TermuxPackage) -> Unit,
    onExtractDone: (index: Int, total: Int) -> Unit,
    onRelocateStart: () -> Unit,
    onLog: (String) -> Unit,
  ) {
    layout.ensureBaseDirectories()
    val staging = layout.stagingDir
    FileTrees.deleteTree(staging)
    FileTrees.deleteTree(layout.usrBackupDir)
    layout.ensureDir(staging)
    var committed = false
    try {
      val packages = TermuxPackages.all
      val totalCount = packages.size
      val totalBytes = TermuxPackages.totalDownloadBytes
      var completedBytes = 0L

      for ((index, pkg) in packages.withIndex()) {
        coroutineContext.ensureActive()
        onPackageDownload(index, totalCount, pkg)
        val cacheFile = File(layout.debCacheDir, "${pkg.name}.deb")
        val baseBytes = completedBytes
        downloader.ensureDownloaded(
          url = TermuxPackages.BASE_URL + pkg.path,
          destination = cacheFile,
          expectedSha256 = pkg.sha256,
          expectedBytes = pkg.sizeBytes,
        ) { done, _ ->
          val overall = (baseBytes + done.coerceAtMost(pkg.sizeBytes)).coerceAtMost(totalBytes)
          onDownloadBytes(overall, totalBytes)
        }
        completedBytes += pkg.sizeBytes
        onDownloadBytes(completedBytes, totalBytes)
      }
      onLog(
        "[install] Downloaded and verified ${packages.size} Termux packages " +
          "(${FileTrees.formatMegabytes(totalBytes)})",
      )

      var totalEntries = 0
      var totalSymlinks = 0
      var totalWritten = 0L
      for ((index, pkg) in packages.withIndex()) {
        coroutineContext.ensureActive()
        onExtractStart(index, totalCount, pkg)
        val stats = extractor.extract(File(layout.debCacheDir, "${pkg.name}.deb"), staging) { message ->
          onLog("[extract] $message")
        }
        totalEntries += stats.entries
        totalSymlinks += stats.symlinks
        totalWritten += stats.bytesWritten
        onExtractDone(index, totalCount)
      }
      onLog(
        "[extract] Extracted $totalEntries entries and $totalSymlinks symlinks " +
          "(${FileTrees.formatMegabytes(totalWritten)})",
      )

      onRelocateStart()
      val patched = RuntimePathRelocator.relocate(staging, layout.usrDir.absolutePath) { message ->
        onLog("[relocate] $message")
      }
      onLog("[relocate] Rewrote the Termux prefix in $patched text files")

      val requiredFiles = listOf(
        "bin/node",
        "bin/opencode",
        "bin/sh",
        "lib/node_modules/npm/bin/npm-cli.js",
        "lib/libc++_shared.so",
        "etc/tls/cert.pem",
      )
      for (relative in requiredFiles) {
        val file = File(staging, relative)
        if (!file.exists() || file.length() == 0L) {
          throw RuntimeFailure("extract", "Required runtime file missing after extraction: $relative")
        }
      }
      layout.ensureDir(File(staging, "etc/tls/certs"))

      commitDirectory(
        staging = staging,
        target = layout.usrDir,
        backup = layout.usrBackupDir,
        label = "runtime",
        failureStep = "extract",
        hint = "Close the running server, free storage, and reinstall the runtime.",
        onLog = onLog,
      )
      committed = true
      markTermuxInstalled()
      onLog("[install] Termux runtime committed to ${layout.usrDir.absolutePath}")
    } catch (e: CancellationException) {
      throw e
    } catch (e: RuntimeFailure) {
      throw e
    } catch (e: IOException) {
      throw RuntimeFailure("extract", "Termux runtime installation failed: ${e.message}", cause = e)
    } finally {
      if (!committed) {
        try {
          FileTrees.deleteTree(staging)
        } catch (e: IOException) {
          onLog("[install] Warning: unable to clean staging after failure: ${e.message}")
        }
      }
    }
  }

  /**
   * Stages `package.json`, the pinned lockfile and `npm ci` output in `openchamber.staging`,
   * then swaps the completed tree into `openchamber` with a backup so a failed install never
   * leaves a half-written app directory.
   */
  suspend fun installOpenChamber(
    lockSha256: String,
    runCommand: suspend (CommandSpec) -> Int,
    onLog: (String) -> Unit,
  ) {
    layout.ensureBaseDirectories()
    val staging = layout.appStagingDir
    FileTrees.deleteTree(staging)
    FileTrees.deleteTree(layout.appBackupDir)
    layout.ensureDir(staging)
    var committed = false
    try {
      copyAsset(ASSET_DIR + "package.json", File(staging, "package.json"))
      copyAsset(ASSET_DIR + "package-lock.json", File(staging, "package-lock.json"))
      val stagedSha = try {
        sha256(File(staging, "package-lock.json"))
      } catch (e: IOException) {
        throw RuntimeFailure("assets", "Failed to hash staged package-lock.json: ${e.message}", cause = e)
      }
      if (stagedSha != lockSha256) {
        throw RuntimeFailure("assets", "Staged package-lock.json checksum changed during copy.")
      }

      val spec = CommandSpec(
        command = listOf(
          layout.nodeBinary.absolutePath,
          layout.npmCli.absolutePath,
          "ci",
          "--allow-remote=root",
          "--os=android",
          "--cpu=arm64",
          "--ignore-scripts",
          "--omit=dev",
          "--no-audit",
          "--no-fund",
        ),
        workingDir = staging,
        environment = layout.environment(),
        label = "npm ci --allow-remote=root --os=android --cpu=arm64 --ignore-scripts --omit=dev",
      )
      val exitCode = runCommand(spec)
      if (exitCode != 0) {
        throw RuntimeFailure(
          "npm install",
          "npm ci exited with code $exitCode.",
          "Check network access and the npm output above. Retrying reuses downloaded packages.",
        )
      }
      val stagedCli = File(staging, "node_modules/@openchamber/web/build/bin/cli.js")
      if (!stagedCli.isFile) {
        throw RuntimeFailure(
          "npm install",
          "OpenChamber CLI is missing after npm ci.",
          "Retry the install; if it persists, check the npm output above.",
        )
      }
      commitDirectory(
        staging = staging,
        target = layout.appDir,
        backup = layout.appBackupDir,
        label = "OpenChamber",
        failureStep = "install",
        hint = "Close the running server, free storage, and retry.",
        onLog = onLog,
      )
      committed = true
    } catch (e: CancellationException) {
      throw e
    } catch (e: RuntimeFailure) {
      throw e
    } catch (e: IOException) {
      throw RuntimeFailure("install", "OpenChamber installation failed: ${e.message}", cause = e)
    } finally {
      if (!committed) {
        try {
          FileTrees.deleteTree(staging)
        } catch (e: IOException) {
          onLog("[install] Warning: unable to clean OpenChamber staging after failure: ${e.message}")
        }
      }
    }
  }

  /**
   * Downloads and verifies a user-supplied runtime bundle, extracts it safely into
   * `custom.staging`, relocates the Termux prefix, and swaps `usr` and `openchamber` into place
   * while keeping the previous runtime available for rollback. User projects, OpenChamber data
   * and home stay untouched.
   */
  suspend fun installCustomRuntime(
    url: String,
    userSha256: String,
    onDownloadProgress: (done: Long, total: Long) -> Unit,
    onExtractStart: () -> Unit,
    onRelocateStart: () -> Unit,
    onCleanupStart: () -> Unit,
    onLog: (String) -> Unit,
  ) {
    val source = HttpDownloader.validateCustomSource(url, userSha256)
    layout.ensureBaseDirectories()
    onLog("[install] Installing custom runtime bundle (user-pinned SHA-256 ${source.sha256.take(12)}...)")

    val available = availableBytes()
    StorageGuard.requireSpace(available, StorageGuard.RESERVE_BYTES)
    onLog(
      "[storage] Available ${FileTrees.formatMegabytes(available)} · " +
        "reserving ${FileTrees.formatMegabytes(StorageGuard.RESERVE_BYTES)} while downloading the custom bundle",
    )

    val archive = File(layout.customCacheDir, CustomRuntimeBundle.ARCHIVE_FILE_NAME)
    downloader.ensureCustomDownloaded(
      url = source.url,
      userSha256 = source.sha256,
      destination = archive,
      expectedBytes = 0L,
      onBytes = onDownloadProgress,
    )
    val archiveBytes = archive.length()
    if (archiveBytes <= 0L) {
      throw RuntimeFailure(
        "verify",
        "Custom runtime bundle is empty.",
        "Upload a complete .tar.xz bundle and retry.",
      )
    }
    onLog(
      "[install] Downloaded and verified custom runtime bundle " +
        "(${FileTrees.formatMegabytes(archiveBytes)})",
    )

    val availableForExtract = availableBytes()
    if (availableForExtract <= StorageGuard.RESERVE_BYTES) {
      throw RuntimeFailure(
        "storage",
        "Not enough free storage to extract the custom runtime: need more than " +
          "${FileTrees.formatMegabytes(StorageGuard.RESERVE_BYTES)}, only " +
          "${FileTrees.formatMegabytes(availableForExtract)} available.",
        "Free up storage and retry.",
      )
    }
    val maxExtractBytes = availableForExtract - StorageGuard.RESERVE_BYTES
    onLog(
      "[storage] Available ${FileTrees.formatMegabytes(availableForExtract)} · " +
        "extraction budget ${FileTrees.formatMegabytes(maxExtractBytes)} " +
        "(reserving ${FileTrees.formatMegabytes(StorageGuard.RESERVE_BYTES)})",
    )

    var committed = false
    try {
      layout.ensureDir(layout.customCacheDir)
      FileTrees.deleteTree(layout.customStagingDir)
      layout.ensureDir(layout.customStagingDir)
      onExtractStart()
      val stats = customExtractor.extract(
        bundleFile = archive,
        destinationRoot = layout.customStagingDir,
        maxBytes = maxExtractBytes,
        onLog = { message -> onLog("[extract] $message") },
      )
      onLog(
        "[extract] Extracted ${stats.entries} entries and ${stats.symlinks} symlinks " +
          "(${FileTrees.formatMegabytes(stats.bytesWritten)})",
      )
      CustomRuntimeBundle.validate(layout.customStagingDir)
      layout.ensureDir(File(layout.customStagingDir, "usr/etc/tls/certs"))
      onRelocateStart()
      val patched = RuntimePathRelocator.relocate(
        File(layout.customStagingDir, "usr"),
        layout.usrDir.absolutePath,
      ) { message -> onLog("[relocate] $message") }
      onLog("[relocate] Rewrote the Termux prefix in $patched text files")

      commitCustomRuntime(layout.customStagingDir, source.sha256, onLog)
      committed = true
      onCleanupStart()
      try {
        FileTrees.deleteTree(layout.customStagingDir)
        FileTrees.clearDirectoryContents(layout.customCacheDir)
        onLog("[install] Cleared custom runtime download cache")
      } catch (e: IOException) {
        onLog("[install] Warning: custom runtime committed but cache cleanup failed: ${e.message}")
      }
      onLog(
        "[install] Custom runtime committed to ${layout.usrDir.absolutePath} " +
          "and ${layout.appDir.absolutePath}",
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: RuntimeFailure) {
      throw e
    } catch (e: IOException) {
      throw RuntimeFailure(
        "install",
        "Custom runtime installation failed: ${e.message}",
        "Close the running server, free storage, and retry.",
        e,
      )
    } finally {
      if (!committed) {
        try {
          FileTrees.deleteTree(layout.customStagingDir)
        } catch (e: IOException) {
          onLog("[install] Warning: unable to clean custom staging after failure: ${e.message}")
        }
      }
    }
  }

  private fun isRealDirectory(file: File): Boolean =
    Files.isDirectory(file.toPath(), LinkOption.NOFOLLOW_LINKS)

  private fun commitCustomRuntime(
    stagingRoot: File,
    sha256: String,
    onLog: (String) -> Unit,
  ) {
    val stagedUsr = File(stagingRoot, "usr")
    val stagedApp = File(stagingRoot, "openchamber")
    if (!isRealDirectory(stagedUsr) || !isRealDirectory(stagedApp)) {
      throw RuntimeFailure(
        "install",
        "Staged custom runtime is missing usr/ or openchamber/ directories.",
        "Close the running server, free storage, and reinstall the runtime.",
      )
    }
    val swaps = listOf(
      TreeSwap(stagedUsr, layout.usrDir, layout.usrBackupDir, "runtime"),
      TreeSwap(stagedApp, layout.appDir, layout.appBackupDir, "OpenChamber"),
    )
    val markerSnapshots = listOf(
      snapshotMarker(layout.termuxMarker),
      snapshotMarker(layout.openChamberMarker),
      snapshotMarker(layout.customMarker),
    )
    val movedAside = BooleanArray(swaps.size)
    val installed = BooleanArray(swaps.size)
    var markerWritten = false
    try {
      for (swap in swaps) {
        FileTrees.deleteTree(swap.backup)
      }
      for ((index, swap) in swaps.withIndex()) {
        if (!FileTrees.existsNoFollow(swap.target)) continue
        try {
          FileTrees.moveAtomically(swap.target, swap.backup)
        } catch (e: IOException) {
          throw RuntimeFailure(
            "install",
            "Unable to move existing ${swap.label} aside: ${swap.target.absolutePath}: ${e.message}",
            "Close the running server, free storage, and retry.",
            e,
          )
        }
        movedAside[index] = true
      }
      for ((index, swap) in swaps.withIndex()) {
        try {
          FileTrees.moveAtomically(swap.staging, swap.target)
        } catch (e: IOException) {
          throw RuntimeFailure(
            "install",
            "Unable to move staged ${swap.label} to ${swap.target.absolutePath}: ${e.message}",
            "Close the running server, free storage, and retry.",
            e,
          )
        }
        installed[index] = true
      }
      writeMarker(layout.customMarker, sha256)
      markerWritten = true
      for (snapshot in listOf(layout.termuxMarker, layout.openChamberMarker)) {
        removeMarkerIfExists(snapshot)
      }
    } catch (e: Exception) {
      val rollbackErrors = ArrayList<String>()
      if (markerWritten) {
        try {
          removeMarkerIfExists(layout.customMarker)
        } catch (rollbackError: Exception) {
          rollbackErrors.add("custom marker: ${rollbackError.message}")
        }
      }
      for (index in swaps.indices.reversed()) {
        val swap = swaps[index]
        if (installed[index]) {
          try {
            FileTrees.deleteTree(swap.target)
          } catch (rollbackError: IOException) {
            rollbackErrors.add("remove new ${swap.label}: ${rollbackError.message}")
          }
        }
        if (movedAside[index] && FileTrees.existsNoFollow(swap.backup)) {
          try {
            FileTrees.moveAtomically(swap.backup, swap.target)
          } catch (rollbackError: IOException) {
            rollbackErrors.add("restore ${swap.label}: ${rollbackError.message}")
          }
        }
      }
      restoreMarkers(markerSnapshots, rollbackErrors)
      if (rollbackErrors.isNotEmpty()) {
        throw RuntimeFailure(
          "install",
          "Unable to commit custom runtime and unable to restore the previous runtime: " +
            rollbackErrors.joinToString("; ") + ". Original failure: ${e.message}",
          "Free storage, restart the app, and reinstall the runtime.",
          e,
        )
      }
      if (e is RuntimeFailure) throw e
      if (e is IOException) {
        throw RuntimeFailure(
          "install",
          "Unable to commit custom runtime: ${e.message}",
          "Close the running server, free storage, and retry.",
          e,
        )
      }
      throw e
    }
    for ((index, swap) in swaps.withIndex()) {
      if (!movedAside[index]) continue
      try {
        FileTrees.deleteTree(swap.backup)
      } catch (e: IOException) {
        onLog(
          "[install] Warning: committed custom runtime but could not remove previous " +
            "${swap.label} copy: ${e.message}",
        )
      }
    }
  }

  private fun snapshotMarker(file: File): MarkerSnapshot {
    if (!file.isFile) return MarkerSnapshot(file, existed = false, content = null)
    val content = try {
      file.readText().trim()
    } catch (e: IOException) {
      throw RuntimeFailure("state", "Failed to read install marker ${file.name}: ${e.message}", cause = e)
    }
    return MarkerSnapshot(file, existed = true, content = content)
  }

  private fun restoreMarkers(snapshots: List<MarkerSnapshot>, errors: MutableList<String>) {
    for (snapshot in snapshots) {
      try {
        if (snapshot.existed) {
          writeMarker(snapshot.file, snapshot.content.orEmpty())
        } else {
          Files.deleteIfExists(snapshot.file.toPath())
        }
      } catch (e: Exception) {
        errors.add("restore marker ${snapshot.file.name}: ${e.message}")
      }
    }
  }

  private fun removeMarkerIfExists(file: File) {
    try {
      Files.deleteIfExists(file.toPath())
    } catch (e: IOException) {
      throw RuntimeFailure("state", "Failed to remove install marker ${file.name}: ${e.message}", cause = e)
    }
  }

  private data class TreeSwap(
    val staging: File,
    val target: File,
    val backup: File,
    val label: String,
  )

  private data class MarkerSnapshot(
    val file: File,
    val existed: Boolean,
    val content: String?,
  )

  /**
   * Moves [target] to [backup], renames [staging] into its place atomically, and removes the
   * backup. Restores [backup] if the final rename fails.
   */
  private fun commitDirectory(
    staging: File,
    target: File,
    backup: File,
    label: String,
    failureStep: String,
    hint: String,
    onLog: (String) -> Unit,
  ) {
    try {
      FileTrees.deleteTree(backup)
    } catch (e: IOException) {
      throw RuntimeFailure(failureStep, "Unable to clear previous $label backup: ${e.message}", hint, e)
    }
    val hadPrevious = FileTrees.existsNoFollow(target)
    if (hadPrevious) {
      try {
        FileTrees.moveAtomically(target, backup)
      } catch (e: IOException) {
        throw RuntimeFailure(
          failureStep,
          "Unable to move existing $label aside: ${target.absolutePath}: ${e.message}",
          hint,
          e,
        )
      }
    }
    try {
      FileTrees.moveAtomically(staging, target)
    } catch (e: IOException) {
      var restored = !hadPrevious
      if (hadPrevious) {
        try {
          FileTrees.moveAtomically(backup, target)
          restored = true
        } catch (restoreError: IOException) {
          throw RuntimeFailure(
            failureStep,
            "Unable to commit staged $label and unable to restore the previous runtime at " +
              "${backup.absolutePath}: ${restoreError.message}",
            "Free storage, restart the app, and reinstall the runtime.",
            restoreError,
          )
        }
      }
      if (restored) {
        throw RuntimeFailure(
          failureStep,
          "Unable to move staged $label to ${target.absolutePath}: ${e.message}",
          hint,
          e,
        )
      }
    }
    try {
      FileTrees.deleteTree(backup)
    } catch (e: IOException) {
      onLog("[install] Warning: committed $label but could not remove previous copy: ${e.message}")
    }
  }

  fun cleanupCaches(onLog: (String) -> Unit) {
    try {
      FileTrees.clearDirectoryContents(layout.debCacheDir)
      FileTrees.clearDirectoryContents(layout.npmCacheDir)
      FileTrees.clearDirectoryContents(layout.customCacheDir)
      onLog("[install] Cleared download caches")
    } catch (e: IOException) {
      throw RuntimeFailure("cleanup", "Failed to clear download caches: ${e.message}", cause = e)
    }
  }

  fun markTermuxInstalled() {
    writeMarker(layout.termuxMarker, TermuxPackages.RUNTIME_ID)
    removeMarkerIfExists(layout.customMarker)
  }

  fun markOpenChamberInstalled(lockSha256: String) {
    writeMarker(layout.openChamberMarker, lockSha256)
  }

  private fun copyAsset(assetPath: String, destination: File) {
    destination.parentFile?.let(layout::ensureDir)
    val temp = File(destination.parentFile, destination.name + ".tmp")
    try {
      context.assets.open(assetPath).use { input ->
        FileOutputStream(temp).use { output ->
          val buffer = ByteArray(BUFFER_SIZE)
          while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) output.write(buffer, 0, read)
          }
        }
      }
      FileTrees.moveAtomically(temp, destination)
    } catch (e: IOException) {
      temp.delete()
      throw RuntimeFailure("assets", "Failed to copy $assetPath: ${e.message}", cause = e)
    }
  }

  private fun writeMarker(file: File, value: String) {
    file.parentFile?.let(layout::ensureDir)
    val temp = File(file.parentFile, file.name + ".tmp")
    try {
      temp.writeText(value)
      FileTrees.moveAtomically(temp, file)
    } catch (e: IOException) {
      temp.delete()
      throw RuntimeFailure("state", "Failed to write install marker ${file.name}: ${e.message}", cause = e)
    }
  }

  private fun readMarker(file: File): String =
    try {
      file.readText().trim()
    } catch (e: IOException) {
      throw RuntimeFailure("state", "Failed to read install marker ${file.name}: ${e.message}", cause = e)
    }

  private fun sha256(file: File): String =
    FileInputStream(file).use(::sha256)

  private fun sha256(input: InputStream): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(BUFFER_SIZE)
    while (true) {
      val read = input.read(buffer)
      if (read < 0) break
      if (read > 0) digest.update(buffer, 0, read)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }

  companion object {
    private const val ASSET_DIR = "openchamber/"
    private const val BUFFER_SIZE = 64 * 1024
  }
}
