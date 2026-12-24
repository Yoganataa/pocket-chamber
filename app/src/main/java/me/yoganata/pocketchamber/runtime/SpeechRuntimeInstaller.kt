package me.yoganata.pocketchamber.runtime

import android.content.Context
import android.os.StatFs
import java.io.File
import java.io.IOException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import me.yoganata.pocketchamber.R

data class SpeechEngineStatus(
  val installed: Boolean,
  val bytes: Long,
)

enum class SpeechInstallPhase {
  DOWNLOADING,
  EXTRACTING,
}

internal data class SpeechPackage(
  val id: String,
  val displayName: String,
  val url: String,
  val bytes: Long,
  val sha256: String,
  val requiredFiles: List<String>,
  val requiredDirs: List<String> = emptyList(),
)

/**
 * Installs the pinned WebAssembly speech packages used by OpenChamber's local dictation and TTS
 * worker. Native Node addons cannot load in the Android runtime, so the host stores verified
 * packages under a persistent directory and exposes a preload shim through NODE_OPTIONS.
 */
class SpeechRuntimeInstaller internal constructor(
  val layout: RuntimeLayout,
  private val downloader: HttpDownloader,
  private val extractor: SpeechArchiveExtractor,
  private val availableBytes: () -> Long,
  private val preloadScript: () -> ByteArray,
) {
  constructor(
    context: Context,
    layout: RuntimeLayout,
    downloader: HttpDownloader = HttpDownloader(),
    extractor: SpeechArchiveExtractor = SpeechArchiveExtractor(),
    availableBytes: () -> Long = { StatFs(layout.filesRoot.absolutePath).availableBytes },
  ) : this(
    layout = layout,
    downloader = downloader,
    extractor = extractor,
    availableBytes = availableBytes,
    preloadScript = {
      context.resources.openRawResource(R.raw.speech_preload).use { it.readBytes() }
    },
  )
  fun status(): SpeechEngineStatus {
    val installed = isInstalled()
    return SpeechEngineStatus(
      installed = installed,
      bytes = if (installed) FileTrees.sizeBytes(layout.speechDir) else 0L,
    )
  }

  fun isInstalled(): Boolean {
    if (!layout.speechMarker.isFile || readMarker(layout.speechMarker) != MARKER) return false
    return hasCompleteTree(layout.speechDir)
  }

  suspend fun install(
    onProgress: (SpeechInstallPhase, Long, Long) -> Unit,
    onLog: (String) -> Unit = {},
  ) {
    layout.ensureBaseDirectories()
    val totalDownload = PACKAGES.sumOf { it.bytes }
    val existingTreeBytes = if (layout.speechDir.isDirectory) FileTrees.sizeBytes(layout.speechDir) else 0L
    val required = StorageGuard.requiredBytes(
      downloadBytes = totalDownload,
      installedBytes = EXTRACTED_ESTIMATE_BYTES + existingTreeBytes,
      openChamberBytes = 0L,
    )
    val available = availableBytes()
    onLog(
      "[speech] Available ${FileTrees.formatMegabytes(available)} · required " +
        "${FileTrees.formatMegabytes(required)} (downloads, extraction, reserve)",
    )
    StorageGuard.requireSpace(available, required)

    val archives = ArrayList<Pair<SpeechPackage, File>>()
    var completedBytes = 0L
    onLog("[speech] Downloading verified speech engine packages")
    for (pkg in PACKAGES) {
      coroutineContext.ensureActive()
      val destination = File(layout.speechCacheDir, "${pkg.id}.tgz")
      val base = completedBytes
      downloader.ensureDownloaded(
        url = pkg.url,
        destination = destination,
        expectedSha256 = pkg.sha256,
        expectedBytes = pkg.bytes,
      ) { done, _ ->
        val overall = (base + done.coerceAtMost(pkg.bytes)).coerceAtMost(totalDownload)
        onProgress(SpeechInstallPhase.DOWNLOADING, overall, totalDownload)
      }
      completedBytes += pkg.bytes
      onProgress(SpeechInstallPhase.DOWNLOADING, completedBytes.coerceAtMost(totalDownload), totalDownload)
      onLog("[speech] Downloaded and verified ${pkg.displayName} ${FileTrees.formatMegabytes(pkg.bytes)}")
      archives.add(pkg to destination)
    }

    installVerifiedPackages(archives, onProgress, onLog)
    try {
      FileTrees.clearDirectoryContents(layout.speechCacheDir)
    } catch (e: IOException) {
      onLog("[speech] Warning: speech engine installed but cache cleanup failed: ${e.message}")
    }
  }

  internal suspend fun installVerifiedPackages(
    archives: List<Pair<SpeechPackage, File>>,
    onProgress: (SpeechInstallPhase, Long, Long) -> Unit = { _, _, _ -> },
    onLog: (String) -> Unit = {},
  ) {
    layout.ensureBaseDirectories()
    val staging = layout.speechStagingDir
    FileTrees.deleteTree(staging)
    FileTrees.deleteTree(layout.speechBackupDir)
    layout.ensureDir(staging)
    var committed = false
    try {
      val preload = readPreloadScript()
      var index = 0
      for ((pkg, archive) in archives) {
        coroutineContext.ensureActive()
        onProgress(SpeechInstallPhase.EXTRACTING, index.toLong(), archives.size.toLong())
        val destination = File(staging, pkg.id)
        layout.ensureDir(destination)
        val stats = extractor.extract(archive, destination)
        verifyPackage(destination, pkg)
        onLog(
          "[speech] Extracted ${pkg.displayName} (${stats.entries} entries, " +
            "${FileTrees.formatMegabytes(stats.bytesWritten)})",
        )
        index++
        onProgress(SpeechInstallPhase.EXTRACTING, index.toLong(), archives.size.toLong())
      }
      val preloadFile = File(staging, "preload.cjs")
      preloadFile.writeBytes(preload)
      if (preloadFile.length() == 0L) {
        throw RuntimeFailure("install", "The speech preload script is empty.")
      }
      File(staging, ".installed").writeText(MARKER + "\n")
      if (!hasCompleteTree(staging)) {
        throw RuntimeFailure("install", "The staged speech engine is incomplete.")
      }
      commitDirectory(staging, layout.speechDir, layout.speechBackupDir, onLog)
      committed = true
      onLog("[speech] Speech engine committed to ${layout.speechDir.absolutePath}")
    } catch (e: CancellationException) {
      throw e
    } catch (e: RuntimeFailure) {
      throw e
    } catch (e: IOException) {
      throw RuntimeFailure("install", "Speech engine installation failed: ${e.message}", cause = e)
    } finally {
      if (!committed) {
        try {
          FileTrees.deleteTree(staging)
        } catch (e: IOException) {
          onLog("[speech] Warning: unable to clean speech staging after failure: ${e.message}")
        }
      }
    }
  }

  fun remove(onLog: (String) -> Unit = {}) {
    try {
      layout.ensureBaseDirectories()
      FileTrees.deleteTree(layout.speechDir)
      FileTrees.deleteTree(layout.speechStagingDir)
      FileTrees.deleteTree(layout.speechBackupDir)
      FileTrees.clearDirectoryContents(layout.speechCacheDir)
      onLog("[speech] Removed local speech engine")
    } catch (e: IOException) {
      throw RuntimeFailure(
        "storage",
        "Unable to remove the local speech engine: ${e.message}",
        "Close running servers, free storage, and retry.",
        e,
      )
    }
  }

  /** Loads both packages through the installed preload and returns a short readiness summary. */
  suspend fun verify(): String {
    if (!isInstalled()) {
      throw RuntimeFailure("verify", "The local speech engine is not installed.")
    }
    if (!layout.nodeBinary.isFile) {
      throw RuntimeFailure("verify", "The runtime is not installed. Set up the runtime first.")
    }
    layout.ensureBaseDirectories()
    val output = ArrayList<String>()
    val executor = ProcessExecutor(layout.tmpDir) { line ->
      val text = line.text.trim()
      if (text.isNotEmpty() && !text.startsWith("[")) {
        output.add(text.take(MAX_VERIFY_LINE_CHARS))
        if (output.size > MAX_VERIFY_LINES) output.removeAt(0)
      }
    }
    val exitCode = executor.run(
      CommandSpec(
        command = listOf(layout.nodeBinary.absolutePath, "-e", VERIFY_SCRIPT),
        workingDir = layout.tmpDir,
        environment = layout.environment(),
        label = "speech engine test",
        sweepRuntimeOrphans = false,
      ),
    )
    val summary = output.lastOrNull { it.contains("ready") }.orEmpty()
    if (exitCode != 0 || summary.isEmpty()) {
      val detail = output.lastOrNull().orEmpty()
      throw RuntimeFailure(
        "verify",
        if (detail.isEmpty()) {
          "Speech engine test exited with code $exitCode."
        } else {
          "Speech engine test failed (code $exitCode): $detail"
        },
        "Reinstall the speech engine in Settings and try again.",
      )
    }
    return summary
  }

  private fun readPreloadScript(): ByteArray =
    try {
      preloadScript()
    } catch (e: IOException) {
      throw RuntimeFailure("install", "Unable to read the speech preload script: ${e.message}", cause = e)
    }

  private fun hasCompleteTree(root: File): Boolean {
    if (!File(root, "preload.cjs").let { it.isFile && it.length() > 0L }) return false
    return PACKAGES.all { pkg -> packageComplete(File(root, pkg.id), pkg) }
  }

  private fun verifyPackage(root: File, pkg: SpeechPackage) {
    if (!packageComplete(root, pkg)) {
      throw RuntimeFailure(
        "extract",
        "${pkg.displayName} is missing required files after extraction.",
        "Clear the cached speech download and retry.",
      )
    }
  }

  private fun packageComplete(root: File, pkg: SpeechPackage): Boolean {
    if (!root.isDirectory) return false
    if (!pkg.requiredFiles.all { relative ->
        val file = File(root, relative)
        file.isFile && file.length() > 0L
      }) {
      return false
    }
    return pkg.requiredDirs.all { relative -> File(root, relative).isDirectory }
  }

  private fun readMarker(file: File): String? =
    try {
      file.readText().trim()
    } catch (e: IOException) {
      null
    }

  private fun commitDirectory(
    staging: File,
    target: File,
    backup: File,
    onLog: (String) -> Unit,
  ) {
    try {
      FileTrees.deleteTree(backup)
    } catch (e: IOException) {
      throw RuntimeFailure("install", "Unable to clear previous speech engine backup: ${e.message}", cause = e)
    }
    val hadPrevious = FileTrees.existsNoFollow(target)
    if (hadPrevious) {
      try {
        FileTrees.moveAtomically(target, backup)
      } catch (e: IOException) {
        throw RuntimeFailure(
          "install",
          "Unable to move existing speech engine aside: ${target.absolutePath}: ${e.message}",
          "Close the running server, free storage, and retry.",
          e,
        )
      }
    }
    try {
      FileTrees.moveAtomically(staging, target)
    } catch (e: IOException) {
      if (hadPrevious) {
        try {
          FileTrees.moveAtomically(backup, target)
        } catch (restoreError: IOException) {
          throw RuntimeFailure(
            "install",
            "Unable to commit the speech engine and unable to restore the previous one at " +
              "${backup.absolutePath}: ${restoreError.message}",
            "Free storage, restart the app, and retry.",
            restoreError,
          )
        }
      }
      throw RuntimeFailure(
        "install",
        "Unable to move the staged speech engine to ${target.absolutePath}: ${e.message}",
        "Close the running server, free storage, and retry.",
        e,
      )
    }
    try {
      FileTrees.deleteTree(backup)
    } catch (e: IOException) {
      onLog("[speech] Warning: committed speech engine but could not remove previous copy: ${e.message}")
    }
  }

  companion object {
    private const val MAX_VERIFY_LINE_CHARS = 300
    private const val MAX_VERIFY_LINES = 12
    internal const val EXTRACTED_ESTIMATE_BYTES = 45L * 1024 * 1024

    internal val PIPER = SpeechPackage(
      id = "piper-phonemize",
      displayName = "Piper phonemizer",
      url = "https://registry.npmjs.org/piper-phonemize/-/piper-phonemize-1.6.1.tgz",
      bytes = 9_268_244L,
      sha256 = "eb2a3bd07b23038dcb7c57d85e11367448eec0fa7b9ad66b95a6572590d3d4bd",
      requiredFiles = listOf(
        "index.js",
        "package.json",
        "piper-phonemize.node.js",
        "piper-phonemize-wasm-nodejs.js",
        "piper-phonemize-wasm-nodejs.wasm",
      ),
      requiredDirs = listOf("espeak-ng-data"),
    )

    internal val SHERPA = SpeechPackage(
      id = "sherpa-onnx",
      displayName = "sherpa-onnx",
      url = "https://registry.npmjs.org/sherpa-onnx/-/sherpa-onnx-2.0.4.tgz",
      bytes = 4_707_521L,
      sha256 = "93ce683c7464732dc245a7a75574d4195da429b5229015364b91b34da8fcc879",
      requiredFiles = listOf(
        "index.js",
        "package.json",
        "sherpa-onnx-asr.js",
        "sherpa-onnx-tts.js",
        "sherpa-onnx-wasm-nodejs.js",
        "sherpa-onnx-wasm-nodejs.wasm",
      ),
    )

    internal val PACKAGES = listOf(PIPER, SHERPA)
    internal val MARKER = "piper-phonemize@1.6.1:${PIPER.sha256}\nsherpa-onnx@2.0.4:${SHERPA.sha256}"

    private const val VERIFY_SCRIPT =
      "const path = require('path');" +
        "const piper = require('piper-phonemize-node');" +
        "const sherpa = require('sherpa-onnx-node');" +
        "const dir = path.dirname(require.resolve('piper-phonemize-node/package.json'));" +
        "const rate = piper.initialize(dir);" +
        "if (!(rate > 0)) throw new Error('piper initialize failed: ' + rate);" +
        "const phones = piper.phonemize('Hello world', 'en-us');" +
        "if (!Array.isArray(phones) || phones.length === 0) throw new Error('piper phonemize failed');" +
        "if (typeof sherpa.OfflineRecognizer !== 'function') throw new Error('sherpa recognizer unavailable');" +
        "if (typeof sherpa.OfflineTts !== 'function') throw new Error('sherpa tts unavailable');" +
        "console.log('Piper ' + piper.version + ' + sherpa-onnx ' + sherpa.version + " +
        "' ready (' + phones.length + ' phoneme sentence)');"
  }
}
