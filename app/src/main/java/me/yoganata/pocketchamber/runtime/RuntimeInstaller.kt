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
import java.nio.file.StandardCopyOption
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

data class PendingOpenChamberVersionTransaction(
  val operation: String,
  val fromVersion: String,
  val toVersion: String,
  val oldState: InstalledOpenChamberState,
) {
  val isRollback: Boolean get() = operation == "rollback"
  val isSwitch: Boolean get() = operation == "switch" || operation == "rollback"
  val label: String
    get() = when (operation) {
      "install" -> "update"
      "rollback" -> "rollback"
      else -> "switch"
    }
}

internal object PendingOpenChamberVersionRecords {
  private const val KEY_OPERATION = "operation"
  private const val KEY_FROM = "fromVersion"
  private const val KEY_TO = "toVersion"
  private const val KEY_OLD_STATE = "oldState"
  private val OPERATIONS = setOf("install", "switch", "rollback")

  fun encode(pending: PendingOpenChamberVersionTransaction): String =
    JSONObject().apply {
      put(KEY_OPERATION, pending.operation)
      put(KEY_FROM, pending.fromVersion)
      put(KEY_TO, pending.toVersion)
      put(KEY_OLD_STATE, JSONObject(OpenChamberVersionRecords.encode(pending.oldState)))
    }.toString()

  fun decode(text: String): PendingOpenChamberVersionTransaction? {
    val json = try {
      JSONObject(text)
    } catch (_: JSONException) {
      return null
    }
    val operation = json.optString(KEY_OPERATION)
    if (operation !in OPERATIONS) return null
    val from = SemanticVersion.parse(json.optString(KEY_FROM))?.toString() ?: return null
    val to = SemanticVersion.parse(json.optString(KEY_TO))?.toString() ?: return null
    if (from == to) return null
    val oldJson = json.optJSONObject(KEY_OLD_STATE) ?: return null
    val oldState = OpenChamberVersionRecords.decode(oldJson.toString()) ?: return null
    if (oldState.activeVersion != from) return null
    return PendingOpenChamberVersionTransaction(
      operation = operation,
      fromVersion = from,
      toVersion = to,
      oldState = oldState,
    )
  }
}

class RuntimeInstaller(
  private val context: Context,
  val layout: RuntimeLayout,
  private val downloader: HttpDownloader = HttpDownloader(),
  private val extractor: DebExtractor = DebExtractor(),
  private val customExtractor: RuntimeBundleExtractor = RuntimeBundleExtractor(),
  private val availableBytes: () -> Long = { StatFs(layout.filesRoot.absolutePath).availableBytes },
) {
  private val versionStore = OpenChamberVersionStore(layout)

  fun isTermuxInstalled(): Boolean {
    if (!layout.termuxMarker.isFile) return false
    if (readMarker(layout.termuxMarker) != TermuxPackages.RUNTIME_ID) return false
    return layout.nodeBinary.isFile &&
      layout.ripgrepBinary.isFile &&
      layout.npmCli.isFile &&
      layout.certFile.isFile &&
      File(layout.usrDir, "lib/libc++_shared.so").isFile
  }

  fun isOpenChamberInstalled(lockSha256: String): Boolean {
    if (!layout.openChamberMarker.isFile) return false
    if (readMarker(layout.openChamberMarker) != lockSha256) return false
    return OpenChamberTree.isValid(layout.appDir) &&
      File(layout.appDir, "node_modules").isDirectory
  }

  /** Cheap existence check used only for the initial UI state; the pipeline re-verifies markers. */
  fun isRuntimePresentQuick(): Boolean {
    if (layout.updatePendingMarker.isFile && layout.termuxMarker.isFile && layout.nodeBinary.isFile) {
      return true
    }
    val appReady = OpenChamberTree.isValid(layout.appDir) &&
      File(layout.appDir, "node_modules").isDirectory
    if (!appReady) return false
    if (layout.customMarker.isFile && CustomRuntimeBundle.isValid(layout.runtimeDir)) {
      return layout.nodeBinary.isFile
    }
    if (!layout.termuxMarker.isFile || !layout.nodeBinary.isFile) return false
    return versionStore.loadOrBootstrap() != null
  }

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

  /** Reads the bundled @openchamber/web version without writing into the installed app directory. */
  suspend fun bundledOpenChamberVersion(): String? =
    withContext(Dispatchers.IO) {
      val text = try {
        context.assets.open(ASSET_DIR + "package.json").bufferedReader().use { it.readText() }
      } catch (e: IOException) {
        throw RuntimeFailure("assets", "Failed to read bundled package.json: ${e.message}", cause = e)
      }
      try {
        JSONObject(text)
          .optJSONObject("dependencies")
          ?.optString(OpenChamberUpdateManifestParser.PACKAGE_NAME)
          ?.trim()
          ?.takeIf { it.isNotEmpty() }
      } catch (e: JSONException) {
        throw RuntimeFailure("assets", "Bundled package.json is invalid: ${e.message}", cause = e)
      }
    }

  fun installedOpenChamberVersion(): String? = readInstalledOpenChamberVersion(layout)

  fun versionState(): InstalledOpenChamberState? = versionStore.loadOrBootstrap()

  fun pendingVersionTransaction(): PendingOpenChamberVersionTransaction? {
    if (!layout.versionTransactionMarker.isFile) return null
    val text = try {
      layout.versionTransactionMarker.readText()
    } catch (e: IOException) {
      throw RuntimeFailure(
        "state",
        "Unable to read pending OpenChamber version transaction: ${e.message}",
        "Restart Pocket Chamber so the interrupted operation can be rolled back.",
        e,
      )
    }
    return PendingOpenChamberVersionRecords.decode(text)
      ?: throw RuntimeFailure(
        "state",
        "Pending OpenChamber version transaction is invalid.",
        "Restart Pocket Chamber to retry recovery; if it persists, reinstall the runtime.",
      )
  }

  /** Bytes currently occupied by a previous Termux tree, needed while staging a replacement. */
  fun existingRuntimeBytes(): Long =
    if (layout.usrDir.isDirectory) FileTrees.sizeBytes(layout.usrDir) else 0L

  /** Bytes currently occupied by the active OpenChamber tree. */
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
      FileTrees.deleteTree(layout.openChamberVersionsDir)
      FileTrees.deleteTree(layout.customStagingDir)
      FileTrees.deleteTree(layout.updateStagingDir)
      versionStore.clear()
      for (marker in listOf(
        layout.termuxMarker,
        layout.openChamberMarker,
        layout.customMarker,
        layout.updateMarker,
        layout.updatePendingMarker,
        layout.versionStoreMarker,
        layout.versionTransactionMarker,
      )) {
        if (marker.exists() && !marker.delete()) {
          throw IOException("Unable to remove install marker ${marker.absolutePath}")
        }
      }
      FileTrees.clearDirectoryContents(layout.debCacheDir)
      FileTrees.clearDirectoryContents(layout.npmCacheDir)
      FileTrees.clearDirectoryContents(layout.customCacheDir)
      FileTrees.clearDirectoryContents(layout.updateCacheDir)
      FileTrees.clearDirectoryContents(layout.catalogCacheDir)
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
        "bin/rg",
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

  /** Installs the bundled OpenChamber tree as a fresh active version. */
  suspend fun installBundledOpenChamber(
    lockSha256: String,
    version: String,
    runCommand: suspend (CommandSpec) -> Int,
    onLog: (String) -> Unit,
  ): InstalledOpenChamberVersion {
    if (pendingVersionTransaction() != null) {
      throw RuntimeFailure(
        "update",
        "A previous OpenChamber version operation is still pending.",
        "Restart Pocket Chamber so the interrupted operation can roll back first.",
      )
    }
    layout.ensureBaseDirectories()
    val staging = layout.appStagingDir
    FileTrees.deleteTree(staging)
    layout.ensureDir(staging)
    var committed = false
    try {
      copyAsset(ASSET_DIR + "package.json", File(staging, "package.json"))
      copyAsset(ASSET_DIR + "package-lock.json", File(staging, "package-lock.json"))
      runNpmCiInStaging(
        staging = staging,
        expectedLockSha256 = lockSha256,
        checksumStep = "assets",
        checksumMessage = "Staged package-lock.json checksum changed during copy.",
        runCommand = runCommand,
      )
      val cached = OpenChamberCatalogCache.read(layout, version)
      val record = versionStore.record(
        version = version,
        lockSha256 = lockSha256,
        sizeBytes = FileTrees.sizeBytes(staging),
        changelog = cached?.changelog.orEmpty(),
        releaseUrl = cached?.releaseUrl,
        bundled = true,
      )
      commitFreshVersion(staging, record)
      committed = true
      return record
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
   * Stages a signed-catalog OpenChamber version with `npm ci`. When an active version exists the
   * commit becomes a pending transaction that must be finalized only after the new server is
   * healthy. Returns null for a fresh install (no previous version to roll back to).
   */
  suspend fun installCatalogOpenChamber(
    entry: OpenChamberCatalogEntry,
    runCommand: suspend (CommandSpec) -> Int,
    onDownloadProgress: (done: Long, total: Long) -> Unit,
    onLog: (String) -> Unit,
  ): PendingOpenChamberVersionTransaction? {
    if (pendingVersionTransaction() != null) {
      throw RuntimeFailure(
        "update",
        "A previous OpenChamber version operation is still pending.",
        "Restart Pocket Chamber so the interrupted operation can roll back first.",
      )
    }
    layout.ensureBaseDirectories()
    val existingState = versionStore.loadOrBootstrap()
    val target = entry.version
    if (existingState != null) {
      if (existingState.activeVersion == target) {
        throw RuntimeFailure(
          "update",
          "OpenChamber $target is already the active version.",
          "Choose another version or wait for a newer catalog release.",
        )
      }
      if (existingState.find(target) != null && versionStore.slotDir(target).isDirectory) {
        val targetRecord = existingState.find(target)!!
        val updated = targetRecord.copy(
          changelog = entry.changelog,
          releaseUrl = entry.releaseUrl,
        )
        return commitVersionTransaction(
          operation = "switch",
          targetRecord = updated,
          oldState = existingState,
          stagingForInstall = null,
          onLog = onLog,
        )
      }
    }
    val artifact = entry.artifact
    val existingBytes = existingOpenChamberBytes()
    val required = StorageGuard.requiredBytes(
      downloadBytes = artifact.sizeBytes,
      installedBytes = existingBytes,
      openChamberBytes = StorageGuard.OPENCHAMBER_INSTALL_ESTIMATE_BYTES,
    )
    val available = availableBytes()
    onLog(
      "[update] Available ${FileTrees.formatMegabytes(available)} · required " +
        "${FileTrees.formatMegabytes(required)} (download, replacement tree, existing tree kept until healthy, reserve)",
    )
    StorageGuard.requireSpace(available, required)
    val staging = layout.appStagingDir
    var committed = false
    try {
      FileTrees.deleteTree(staging)
      layout.ensureDir(staging)
      File(staging, "package.json").writeText(entry.packageJson)
      val lockFile = layout.updateLockFile
      downloader.ensureDownloaded(
        url = artifact.url,
        destination = lockFile,
        expectedSha256 = artifact.sha256,
        expectedBytes = artifact.sizeBytes,
      ) { done, total -> onDownloadProgress(done, total) }
      validateUpdateLockfile(lockFile, target)
      lockFile.copyTo(File(staging, "package-lock.json"), overwrite = true)
      onLog(
        "[update] Verified OpenChamber $target lockfile " +
          "(${FileTrees.formatMegabytes(artifact.sizeBytes)})",
      )
      runNpmCiInStaging(
        staging = staging,
        expectedLockSha256 = artifact.sha256,
        checksumStep = "verify",
        checksumMessage = "Staged update package-lock.json checksum changed during copy.",
        runCommand = runCommand,
      )
      val record = versionStore.record(
        version = target,
        lockSha256 = artifact.sha256,
        sizeBytes = FileTrees.sizeBytes(staging),
        changelog = entry.changelog,
        releaseUrl = entry.releaseUrl,
        bundled = false,
      )
      if (existingState == null) {
        commitFreshVersion(staging, record)
        committed = true
        return null
      }
      val pending = commitVersionTransaction(
        operation = "install",
        targetRecord = record,
        oldState = existingState,
        stagingForInstall = staging,
        onLog = onLog,
      )
      committed = true
      return pending
    } catch (e: CancellationException) {
      throw e
    } catch (e: RuntimeFailure) {
      throw e
    } catch (e: IOException) {
      throw RuntimeFailure(
        "install",
        "OpenChamber package installation failed: ${e.message}",
        "Free storage and retry, or reinstall the runtime.",
        e,
      )
    } finally {
      if (!committed) {
        try {
          FileTrees.deleteTree(staging)
        } catch (e: IOException) {
          onLog("[update] Warning: unable to clean package staging after failure: ${e.message}")
        }
      }
    }
  }

  /** Switches (or rolls back) to another installed OpenChamber version using a pending swap. */
  fun switchOpenChamber(
    targetVersion: String,
    rollback: Boolean = false,
    onLog: (String) -> Unit = {},
  ): PendingOpenChamberVersionTransaction {
    if (pendingVersionTransaction() != null) {
      throw RuntimeFailure(
        "update",
        "A previous OpenChamber version operation is still pending.",
        "Restart Pocket Chamber so the interrupted operation can roll back first.",
      )
    }
    val state = versionStore.loadOrBootstrap()
      ?: throw RuntimeFailure(
        "version",
        "OpenChamber is not installed.",
        "Finish runtime setup before switching versions.",
      )
    val target = SemanticVersion.parse(targetVersion)?.toString()
      ?: throw RuntimeFailure("version", "Invalid OpenChamber version '$targetVersion'.")
    if (target == state.activeVersion) {
      throw RuntimeFailure("version", "OpenChamber $target is already the active version.")
    }
    val record = state.find(target)
      ?: throw RuntimeFailure(
        "version",
        "OpenChamber $target is not installed.",
        "Download it from the catalog first.",
      )
    val targetSlot = versionStore.slotDir(target)
    if (!OpenChamberTree.isValid(targetSlot)) {
      throw RuntimeFailure(
        "version",
        "The installed OpenChamber $target tree is incomplete.",
        "Download $target again to repair it.",
      )
    }
    if (!OpenChamberTree.isValid(layout.appDir)) {
      throw RuntimeFailure(
        "version",
        "The active OpenChamber ${state.activeVersion} tree is incomplete.",
        "Reinstall the runtime to recover.",
      )
    }
    return commitVersionTransaction(
      operation = if (rollback) "rollback" else "switch",
      targetRecord = record,
      oldState = state,
      stagingForInstall = null,
      onLog = onLog,
    )
  }

  private fun commitFreshVersion(staging: File, record: InstalledOpenChamberVersion) {
    var moved = false
    try {
      FileTrees.deleteTree(layout.appDir)
      FileTrees.deleteTree(layout.openChamberVersionsDir)
      FileTrees.moveAtomically(staging, layout.appDir)
      moved = true
      val state = InstalledOpenChamberState(
        activeVersion = record.version,
        previousVersion = null,
        versions = listOf(record),
      )
      versionStore.save(state)
      writeMarker(layout.openChamberMarker, record.lockSha256)
      removeMarkerIfExists(layout.updateMarker)
      removeMarkerIfExists(layout.versionTransactionMarker)
      removeMarkerIfExists(layout.updatePendingMarker)
    } catch (e: Exception) {
      if (moved) {
        try {
          FileTrees.deleteTree(layout.appDir)
        } catch (_: IOException) {
          // Original failure is more useful than cleanup failure.
        }
      }
      if (e is RuntimeFailure) throw e
      if (e is IOException) {
        throw RuntimeFailure(
          "install",
          "Unable to commit OpenChamber ${record.version}: ${e.message}",
          "Free storage and retry.",
          e,
        )
      }
      throw e
    }
  }

  private fun commitVersionTransaction(
    operation: String,
    targetRecord: InstalledOpenChamberVersion,
    oldState: InstalledOpenChamberState,
    stagingForInstall: File?,
    onLog: (String) -> Unit,
  ): PendingOpenChamberVersionTransaction {
    val oldActive = oldState.activeVersion
    val target = targetRecord.version
    if (target == oldActive) {
      throw RuntimeFailure("version", "OpenChamber $target is already active.")
    }
    val pending = PendingOpenChamberVersionTransaction(
      operation = operation,
      fromVersion = oldActive,
      toVersion = target,
      oldState = oldState,
    )
    writeMarker(layout.versionTransactionMarker, PendingOpenChamberVersionRecords.encode(pending))
    try {
      layout.ensureDir(layout.openChamberVersionsDir)
      val oldActiveSlot = versionStore.slotDir(oldActive)
      val targetSlot = versionStore.slotDir(target)
      if (operation == "install") {
        val staging = stagingForInstall
          ?: throw RuntimeFailure("install", "Missing staged OpenChamber tree for $target.")
        FileTrees.deleteTree(targetSlot)
        FileTrees.deleteTree(oldActiveSlot)
        FileTrees.moveAtomically(layout.appDir, oldActiveSlot)
        FileTrees.moveAtomically(staging, layout.appDir)
        val oldActiveRecord = oldState.active()
        val newState = InstalledOpenChamberState(
          activeVersion = target,
          previousVersion = oldActive,
          versions = listOf(targetRecord, oldActiveRecord),
        )
        versionStore.save(newState)
      } else {
        if (!FileTrees.existsNoFollow(targetSlot)) {
          throw RuntimeFailure("version", "OpenChamber $target is missing from the version store.")
        }
        FileTrees.deleteTree(oldActiveSlot)
        FileTrees.moveAtomically(layout.appDir, oldActiveSlot)
        FileTrees.moveAtomically(targetSlot, layout.appDir)
        val updatedVersions = oldState.versions.map { record ->
          if (record.version == target) targetRecord else record
        }
        val newState = oldState.copy(
          activeVersion = target,
          previousVersion = oldActive,
          versions = updatedVersions,
        )
        versionStore.save(newState)
      }
      writeMarker(layout.openChamberMarker, targetRecord.lockSha256)
      removeMarkerIfExists(layout.updateMarker)
      return pending
    } catch (e: Exception) {
      val rollbackError = try {
        restoreOldState(oldState)
        removeMarkerIfExists(layout.versionTransactionMarker)
        cleanupAfterVersionMove(onLog)
        null
      } catch (rollback: Exception) {
        rollback
      }
      if (rollbackError != null) {
        throw RuntimeFailure(
          "install",
          "OpenChamber $operation failed and rollback was incomplete: ${rollbackError.message}. " +
            "Original error: ${e.message ?: e::class.java.simpleName}",
          "Restart Pocket Chamber so pending recovery can retry the rollback, or reinstall the runtime.",
          e,
        )
      }
      if (e is RuntimeFailure) throw e
      if (e is IOException) {
        throw RuntimeFailure(
          "install",
          "Unable to commit OpenChamber $operation to $target: ${e.message}",
          "Restart Pocket Chamber and retry.",
          e,
        )
      }
      throw e
    }
  }

  private suspend fun runNpmCiInStaging(
    staging: File,
    expectedLockSha256: String,
    checksumStep: String,
    checksumMessage: String,
    runCommand: suspend (CommandSpec) -> Int,
  ) {
    val stagedSha = try {
      sha256(File(staging, "package-lock.json"))
    } catch (e: IOException) {
      throw RuntimeFailure(checksumStep, "Failed to hash staged package-lock.json: ${e.message}", cause = e)
    }
    if (stagedSha != expectedLockSha256) {
      throw RuntimeFailure(checksumStep, checksumMessage)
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
    CustomRuntimeBundle.removeShadowedNodePty(staging)
    val treeProblem = CustomRuntimeBundle.openChamberTreeProblem(staging)
    if (treeProblem != null) {
      throw RuntimeFailure(
        "verify",
        "OpenChamber tree is missing or has an invalid required file after npm ci: $treeProblem",
        "Retry the install; if it persists, check the npm output above.",
      )
    }
  }

  private fun validateUpdateLockfile(lockFile: File, expectedVersion: String) {
    val text = try {
      lockFile.readText()
    } catch (e: IOException) {
      throw RuntimeFailure("verify", "Unable to read update lockfile: ${e.message}", cause = e)
    }
    val root = try {
      JSONObject(text)
    } catch (e: JSONException) {
      throw RuntimeFailure("verify", "Update lockfile is not valid JSON: ${e.message}", cause = e)
    }
    val packages = root.optJSONObject("packages")
      ?: throw RuntimeFailure("verify", "Update lockfile has no packages section.")
    val rootSpec = packages.optJSONObject("")
      ?.optJSONObject("dependencies")
      ?.optString(OpenChamberUpdateManifestParser.PACKAGE_NAME)
    if (rootSpec != expectedVersion) {
      throw RuntimeFailure(
        "verify",
        "Update lockfile root dependency pins ${OpenChamberUpdateManifestParser.PACKAGE_NAME} " +
          "'$rootSpec' instead of '$expectedVersion'.",
      )
    }
    val lockedVersion = packages
      .optJSONObject("node_modules/${OpenChamberUpdateManifestParser.PACKAGE_NAME}")
      ?.optString("version")
      ?.trim()
    if (lockedVersion != expectedVersion) {
      throw RuntimeFailure(
        "verify",
        "Update lockfile resolves ${OpenChamberUpdateManifestParser.PACKAGE_NAME} " +
          "'$lockedVersion' instead of '$expectedVersion'.",
      )
    }
  }

  /** Recovers an interrupted version transaction or legacy pending update before startup. */
  fun recoverInterruptedVersionTransaction(onLog: (String) -> Unit = {}) {
    if (layout.versionTransactionMarker.isFile) {
      val pending = pendingVersionTransaction()
      if (pending == null) {
        removeMarkerIfExists(layout.versionTransactionMarker)
        cleanupAfterVersionMove(onLog)
      } else {
        onLog("[${pending.label}] Recovering interrupted OpenChamber ${pending.toVersion} ${pending.label}")
        rollbackPendingVersionTransaction(onLog)
      }
    }
    if (layout.updatePendingMarker.isFile) {
      recoverLegacyPendingUpdate(onLog)
    }
  }

  /** Restores the old version, trees, and state from a pending version transaction. */
  fun rollbackPendingVersionTransaction(onLog: (String) -> Unit = {}) {
    val pending = pendingVersionTransaction() ?: return
    val errors = ArrayList<String>()
    try {
      restoreOldState(pending.oldState)
    } catch (e: Exception) {
      errors.add(e.message ?: e::class.java.simpleName)
    }
    if (errors.isEmpty()) {
      try {
        removeMarkerIfExists(layout.versionTransactionMarker)
      } catch (e: Exception) {
        errors.add("pending marker: ${e.message}")
      }
    }
    cleanupAfterVersionMove(onLog)
    if (errors.isNotEmpty()) {
      throw RuntimeFailure(
        "update",
        "Unable to roll back the pending OpenChamber ${pending.label}: ${errors.joinToString("; ")}",
        "Restart Pocket Chamber to retry the rollback; if it still fails, reinstall the runtime.",
      )
    }
    onLog("[${pending.label}] Rolled back to OpenChamber ${pending.fromVersion}")
  }

  /** Confirms a healthy new version, removes its pending marker, and prunes old retained trees. */
  fun finalizePendingVersionTransaction(onLog: (String) -> Unit = {}) {
    val pending = pendingVersionTransaction() ?: return
    try {
      removeMarkerIfExists(layout.versionTransactionMarker)
    } catch (e: Exception) {
      throw RuntimeFailure(
        "update",
        "Unable to finish OpenChamber ${pending.toVersion} ${pending.label}: ${e.message}",
        "The previous version is still available; restart Pocket Chamber to retry.",
        e,
      )
    }
    val state = versionStore.load()
    if (state != null) {
      val keep = state.versions.map { it.version }.toSet()
      for (slotVersion in versionStore.installedSlotVersions()) {
        if (slotVersion !in keep) {
          try {
            FileTrees.deleteTree(versionStore.slotDir(slotVersion))
          } catch (e: IOException) {
            onLog("[update] Warning: could not prune old OpenChamber $slotVersion: ${e.message}")
          }
        }
      }
      // Remove any duplicate slot of the active version if a partial move left one behind.
      if (keep.contains(state.activeVersion) && versionStore.slotDir(state.activeVersion).exists()) {
        try {
          FileTrees.deleteTree(versionStore.slotDir(state.activeVersion))
        } catch (e: IOException) {
          onLog("[update] Warning: could not remove active version slot: ${e.message}")
        }
      }
    }
    cleanupAfterVersionMove(onLog)
    onLog("[${pending.label}] Finalized OpenChamber ${pending.toVersion}")
  }

  private fun restoreOldState(oldState: InstalledOpenChamberState) {
    layout.ensureDir(layout.openChamberVersionsDir)
    val oldActive = oldState.activeVersion
    val oldActiveSlot = versionStore.slotDir(oldActive)
    val appTreeVersion = OpenChamberTree.capabilities(layout.appDir)?.version
      ?: runCatching { readPackageVersion(layout.appDir) }.getOrNull()

    if (appTreeVersion != null && appTreeVersion != oldActive) {
      if (oldState.find(appTreeVersion) != null) {
        val destination = versionStore.slotDir(appTreeVersion)
        if (FileTrees.existsNoFollow(destination)) {
          FileTrees.deleteTree(layout.appDir)
        } else {
          FileTrees.moveAtomically(layout.appDir, destination)
        }
      } else {
        FileTrees.deleteTree(layout.appDir)
      }
    }

    val appExists = FileTrees.existsNoFollow(layout.appDir)
    val currentVersion = OpenChamberTree.capabilities(layout.appDir)?.version
    if (!(appExists && currentVersion == oldActive)) {
      if (FileTrees.existsNoFollow(layout.appDir)) {
        FileTrees.deleteTree(layout.appDir)
      }
      if (!FileTrees.existsNoFollow(oldActiveSlot)) {
        throw RuntimeFailure(
          "update",
          "Old OpenChamber $oldActive tree is missing from both active and slot storage.",
          "Restart Pocket Chamber to retry recovery; if it persists, reinstall the runtime.",
        )
      }
      FileTrees.moveAtomically(oldActiveSlot, layout.appDir)
    } else if (FileTrees.existsNoFollow(oldActiveSlot)) {
      FileTrees.deleteTree(oldActiveSlot)
    }

    if (!OpenChamberTree.isValid(layout.appDir)) {
      throw RuntimeFailure(
        "update",
        "Restored OpenChamber $oldActive tree failed validation.",
        "Reinstall the runtime to recover.",
      )
    }

    val keepVersions = oldState.versions.map { it.version }.toSet()
    for (slotVersion in versionStore.installedSlotVersions()) {
      if (slotVersion == oldActive) {
        if (FileTrees.existsNoFollow(versionStore.slotDir(slotVersion))) {
          FileTrees.deleteTree(versionStore.slotDir(slotVersion))
        }
        continue
      }
      if (slotVersion !in keepVersions) {
        FileTrees.deleteTree(versionStore.slotDir(slotVersion))
      }
    }
    for (record in oldState.versions) {
      if (record.version == oldActive) continue
      val slot = versionStore.slotDir(record.version)
      if (!OpenChamberTree.isValid(slot)) {
        throw RuntimeFailure(
          "update",
          "Retained OpenChamber ${record.version} tree is missing after rollback.",
          "Restart Pocket Chamber to retry recovery; if it persists, reinstall the runtime.",
        )
      }
    }

    versionStore.save(oldState)
    writeMarker(layout.openChamberMarker, oldState.active().lockSha256)
    removeMarkerIfExists(layout.updateMarker)
  }

  private fun cleanupAfterVersionMove(onLog: (String) -> Unit) {
    for (directory in listOf(layout.appStagingDir, layout.updateStagingDir)) {
      try {
        FileTrees.deleteTree(directory)
      } catch (e: IOException) {
        onLog("[update] Warning: unable to clean staging directory ${directory.name}: ${e.message}")
      }
    }
    try {
      FileTrees.clearDirectoryContents(layout.updateCacheDir)
    } catch (e: IOException) {
      onLog("[update] Warning: unable to clear update cache: ${e.message}")
    }
  }

  /** Removes an inactive installed version; the active version is never deleted. */
  fun deleteInstalledVersion(version: String, onLog: (String) -> Unit = {}): InstalledOpenChamberState {
    if (pendingVersionTransaction() != null) {
      throw RuntimeFailure(
        "version",
        "Wait for the running OpenChamber version operation to finish before deleting versions.",
      )
    }
    val state = versionStore.loadOrBootstrap()
      ?: throw RuntimeFailure("version", "OpenChamber is not installed.")
    val target = SemanticVersion.parse(version)?.toString()
      ?: throw RuntimeFailure("version", "Invalid OpenChamber version '$version'.")
    if (target == state.activeVersion) {
      throw RuntimeFailure(
        "version",
        "OpenChamber $target is active and cannot be deleted.",
        "Switch to another version before deleting it.",
      )
    }
    if (state.find(target) == null) {
      throw RuntimeFailure("version", "OpenChamber $target is not installed.")
    }
    try {
      FileTrees.deleteTree(versionStore.slotDir(target))
    } catch (e: IOException) {
      throw RuntimeFailure(
        "storage",
        "Unable to delete OpenChamber $target: ${e.message}",
        "Free storage and retry.",
        e,
      )
    }
    val remaining = state.versions.filterNot { it.version == target }
    val nextState = state.copy(
      previousVersion = if (state.previousVersion == target) null else state.previousVersion,
      versions = remaining,
    )
    versionStore.save(nextState)
    onLog("[version] Deleted installed OpenChamber $target")
    return nextState
  }

  private fun recoverLegacyPendingUpdate(onLog: (String) -> Unit) {
    val marker = layout.updatePendingMarker
    val text = try {
      marker.readText()
    } catch (e: IOException) {
      throw RuntimeFailure("update", "Unable to read legacy pending update marker: ${e.message}", cause = e)
    }
    val json = try {
      JSONObject(text)
    } catch (_: JSONException) {
      throw RuntimeFailure(
        "state",
        "Legacy pending update marker is invalid.",
        "Restart Pocket Chamber to retry recovery; if it persists, reinstall the runtime.",
      )
    }
    val errors = ArrayList<String>()
    try {
      if (FileTrees.existsNoFollow(layout.appBackupDir)) {
        if (FileTrees.existsNoFollow(layout.appDir)) FileTrees.deleteTree(layout.appDir)
        FileTrees.moveAtomically(layout.appBackupDir, layout.appDir)
      }
      if (FileTrees.existsNoFollow(layout.usrBackupDir)) {
        if (FileTrees.existsNoFollow(layout.usrDir)) FileTrees.deleteTree(layout.usrDir)
        FileTrees.moveAtomically(layout.usrBackupDir, layout.usrDir)
      }
    } catch (e: Exception) {
      errors.add(e.message ?: e::class.java.simpleName)
    }
    val markers = json.optJSONObject("markers")
    if (markers != null) {
      val mapping = mapOf(
        layout.termuxMarker.name to layout.termuxMarker,
        layout.openChamberMarker.name to layout.openChamberMarker,
        layout.customMarker.name to layout.customMarker,
        layout.updateMarker.name to layout.updateMarker,
      )
      for ((name, file) in mapping) {
        if (!markers.has(name)) continue
        val value = markers.opt(name)
        try {
          if (value == null || value == JSONObject.NULL) {
            Files.deleteIfExists(file.toPath())
          } else {
            writeMarker(file, value.toString())
          }
        } catch (e: Exception) {
          errors.add("$name: ${e.message}")
        }
      }
    }
    if (errors.isNotEmpty()) {
      throw RuntimeFailure(
        "update",
        "Unable to recover legacy pending OpenChamber update: ${errors.joinToString("; ")}",
        "Restart Pocket Chamber to retry recovery; if it persists, reinstall the runtime.",
      )
    }
    removeMarkerIfExists(marker)
    for (directory in listOf(layout.appStagingDir, layout.updateStagingDir)) {
      try {
        FileTrees.deleteTree(directory)
      } catch (e: IOException) {
        onLog("[update] Warning: unable to clean legacy update staging: ${e.message}")
      }
    }
    try {
      FileTrees.clearDirectoryContents(layout.updateCacheDir)
    } catch (e: IOException) {
      onLog("[update] Warning: unable to clear legacy update cache: ${e.message}")
    }
    onLog("[update] Recovered interrupted legacy OpenChamber update")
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
      for (snapshot in listOf(layout.termuxMarker, layout.openChamberMarker, layout.updateMarker, layout.versionTransactionMarker)) {
        removeMarkerIfExists(snapshot)
      }
      versionStore.clear()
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

  fun cleanupCaches(onLog: (String) -> Unit) {
    try {
      FileTrees.clearDirectoryContents(layout.debCacheDir)
      FileTrees.clearDirectoryContents(layout.npmCacheDir)
      FileTrees.clearDirectoryContents(layout.customCacheDir)
      FileTrees.clearDirectoryContents(layout.updateCacheDir)
      onLog("[install] Cleared download caches")
    } catch (e: IOException) {
      throw RuntimeFailure("cleanup", "Failed to clear download caches: ${e.message}", cause = e)
    }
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

  private fun removeMarkerIfExists(file: File) {
    try {
      Files.deleteIfExists(file.toPath())
    } catch (e: IOException) {
      throw RuntimeFailure("state", "Failed to remove install marker ${file.name}: ${e.message}", cause = e)
    }
  }

  private fun readMarker(file: File): String =
    try {
      file.readText().trim()
    } catch (e: IOException) {
      throw RuntimeFailure("state", "Failed to read install marker ${file.name}: ${e.message}", cause = e)
    }

  private fun markTermuxInstalled() {
    writeMarker(layout.termuxMarker, TermuxPackages.RUNTIME_ID)
    removeMarkerIfExists(layout.customMarker)
  }

  private fun readPackageVersion(root: File): String? {
    val packageJson = File(root, "node_modules/@openchamber/web/package.json")
    if (!packageJson.isFile) return null
    return JSONObject(packageJson.readText()).optString("version").trim().takeIf { it.isNotEmpty() }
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
