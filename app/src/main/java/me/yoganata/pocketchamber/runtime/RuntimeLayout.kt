package me.yoganata.pocketchamber.runtime

import android.content.Context
import java.io.File
import java.io.IOException
import me.yoganata.pocketchamber.R

class RuntimeLayout(
  filesRoot: File,
  private val runtimePreload: (() -> ByteArray)? = null,
  private val terminalPrompt: (() -> ByteArray)? = null,
) {
  constructor(context: Context) : this(
    filesRoot = context.filesDir,
    runtimePreload = {
      context.resources.openRawResource(R.raw.runtime_preload).use { it.readBytes() }
    },
    terminalPrompt = {
      context.resources.openRawResource(R.raw.terminal_prompt).use { it.readBytes() }
    },
  )

  val filesRoot: File = filesRoot

  val runtimeDir: File = File(filesRoot, "runtime")
  val runtimePreloadFile: File = File(runtimeDir, "runtime_preload.cjs")
  val terminalPromptFile: File = File(runtimeDir, "terminal_prompt.sh")
  val usrDir: File = File(runtimeDir, "usr")
  val stagingDir: File = File(runtimeDir, "usr.staging")
  val usrBackupDir: File = File(runtimeDir, "usr.previous")
  val binDir: File = File(usrDir, "bin")
  val libDir: File = File(usrDir, "lib")
  val certFile: File = File(usrDir, "etc/tls/cert.pem")
  val certDir: File = File(usrDir, "etc/tls/certs")
  val nodeBinary: File = File(binDir, "node")
  val bashBinary: File = File(binDir, "bash")
  val ripgrepBinary: File = File(binDir, "rg")
  val npmCli: File = File(usrDir, "lib/node_modules/npm/bin/npm-cli.js")
  val gitExecDir: File = File(usrDir, "libexec/git-core")

  val homeDir: File = File(runtimeDir, "home")
  val bashRcFile: File = File(homeDir, ".bashrc")
  val appDir: File = File(runtimeDir, "openchamber")
  val appStagingDir: File = File(runtimeDir, "openchamber.staging")
  val appBackupDir: File = File(runtimeDir, "openchamber.previous")
  val openChamberVersionsDir: File = File(runtimeDir, "openchamber-versions")
  val customStagingDir: File = File(runtimeDir, "custom.staging")
  val updateStagingDir: File = File(runtimeDir, "update.staging")
  val dataDir: File = File(runtimeDir, "openchamber-data")
  val tmpDir: File = File(runtimeDir, "tmp")
  val cacheDir: File = File(runtimeDir, "cache")
  val debCacheDir: File = File(cacheDir, "debs")
  val npmCacheDir: File = File(cacheDir, "npm")
  val customCacheDir: File = File(cacheDir, "custom")
  val updateCacheDir: File = File(cacheDir, "update")
  val catalogCacheDir: File = File(cacheDir, "catalog/changelogs")
  val speechCacheDir: File = File(cacheDir, "speech")

  /**
   * Short app-private socket root for OpenCode's persistent PTY daemon. The runtime's
   * nested state path can exceed the bionic sockaddr_un limit, and Android's /tmp is
   * read-only, so the daemon must be pointed here explicitly.
   */
  val ptySocketDir: File = File(filesRoot, "pty")

  /** User projects live outside the reinstallable runtime so reinstalls keep them. */
  val workspaceDir: File = File(filesRoot, "workspace")

  /** Local speech engine files live outside the reinstallable runtime so reinstalls keep them. */
  val speechDir: File = File(filesRoot, "speech")
  val speechStagingDir: File = File(filesRoot, "speech.staging")
  val speechBackupDir: File = File(filesRoot, "speech.previous")
  val speechPreloadFile: File = File(speechDir, "preload.cjs")
  val speechMarker: File = File(speechDir, ".installed")

  val openChamberPackageDir: File = File(appDir, "node_modules/@openchamber/web")
  val termuxMarker: File = File(runtimeDir, ".termux-installed")
  val openChamberMarker: File = File(runtimeDir, ".openchamber-installed")
  val customMarker: File = File(runtimeDir, ".custom-runtime-installed")
  val versionStoreMarker: File = File(runtimeDir, ".openchamber-versions")
  val versionTransactionMarker: File = File(runtimeDir, ".openchamber-version-pending")
  val updateMarker: File = File(runtimeDir, ".openchamber-update")
  val updatePendingMarker: File = File(runtimeDir, ".openchamber-update-pending")
  val updateLockFile: File = File(updateCacheDir, "package-lock.json")

  fun ensureBaseDirectories() {
    val dirs = listOf(
      runtimeDir,
      homeDir,
      File(homeDir, ".config"),
      File(homeDir, ".local/share"),
      File(homeDir, ".local/state"),
      File(homeDir, ".cache"),
      appDir,
      dataDir,
      tmpDir,
      cacheDir,
      debCacheDir,
      npmCacheDir,
      customCacheDir,
      updateCacheDir,
      catalogCacheDir,
      speechCacheDir,
      ptySocketDir,
      workspaceDir,
    )
    dirs.forEach(::ensureDir)
    // Node's system-CA merge reads SSL_CERT_DIR in addition to SSL_CERT_FILE.
    // Keep an empty directory under the installed runtime so it does not probe
    // the compiled-in Termux prefix.
    if (usrDir.isDirectory) ensureDir(certDir)
    ensureRuntimePreload()
    ensureTerminalPrompt()
  }

  private fun ensureRuntimePreload() {
    val loadScript = runtimePreload ?: return
    try {
      val bytes = loadScript()
      if (bytes.isEmpty()) {
        throw RuntimeFailure("storage", "The runtime preload script is empty.")
      }
      val existing = if (runtimePreloadFile.isFile) runtimePreloadFile.readBytes() else null
      if (existing != null && existing.contentEquals(bytes)) return
      runtimePreloadFile.writeBytes(bytes)
    } catch (e: IOException) {
      throw RuntimeFailure(
        "storage",
        "Unable to write runtime preload script: ${e.message}",
        "Free up storage and retry.",
        e,
      )
    }
  }

  private fun ensureTerminalPrompt() {
    val loadPrompt = terminalPrompt ?: return
    try {
      val bytes = loadPrompt()
      if (bytes.isEmpty()) {
        throw RuntimeFailure("storage", "The terminal prompt script is empty.")
      }
      val existingPrompt = if (terminalPromptFile.isFile) terminalPromptFile.readBytes() else null
      if (existingPrompt == null || !existingPrompt.contentEquals(bytes)) {
        terminalPromptFile.writeBytes(bytes)
      }

      val existingRc = if (bashRcFile.exists()) bashRcFile.readText() else ""
      val updatedRc = withTerminalPromptBlock(existingRc)
      if (!bashRcFile.isFile || updatedRc != existingRc) bashRcFile.writeText(updatedRc)
    } catch (e: IOException) {
      throw RuntimeFailure(
        "storage",
        "Unable to write terminal prompt configuration: ${e.message}",
        "Free up storage and retry.",
        e,
      )
    }
  }

  private fun withTerminalPromptBlock(existing: String): String {
    val content = removeTerminalPromptBlock(existing).trimEnd('\n')
    return if (content.isEmpty()) {
      "$SHELL_RC_BLOCK\n"
    } else {
      "$content\n\n$SHELL_RC_BLOCK\n"
    }
  }

  private fun removeTerminalPromptBlock(existing: String): String {
    val begin = existing.indexOf(SHELL_RC_BEGIN)
    if (begin < 0) return existing
    val end = existing.indexOf(SHELL_RC_END, begin)
    if (end < 0) return existing
    var afterEnd = end + SHELL_RC_END.length
    if (afterEnd < existing.length && existing[afterEnd] == '\n') afterEnd++
    val remaining = existing.substring(0, begin) + existing.substring(afterEnd)
    return if (begin == 0) remaining.trimStart('\n') else remaining
  }

  fun ensureDir(dir: File) {
    if (dir.isDirectory) return
    if (!dir.mkdirs() && !dir.isDirectory) {
      throw RuntimeFailure("storage", "Unable to create directory: ${dir.absolutePath}")
    }
  }

  /** Capability-based presence check; the installer validates the full tree before commits. */
  fun hasBundledOpenCodeServer(): Boolean = OpenChamberTree.isValid(appDir)

  /** Cheap presence check; SpeechRuntimeInstaller validates the pinned marker and package files. */
  fun speechEnginePresent(): Boolean =
    speechMarker.isFile &&
      speechPreloadFile.isFile &&
      File(speechDir, "piper-phonemize/index.js").isFile &&
      File(speechDir, "sherpa-onnx/index.js").isFile

  fun environment(extra: Map<String, String> = emptyMap()): Map<String, String> {
    val usr = usrDir.absolutePath
    val env = linkedMapOf(
      "HOME" to homeDir.absolutePath,
      "TMPDIR" to tmpDir.absolutePath,
      "TMP" to tmpDir.absolutePath,
      "TEMP" to tmpDir.absolutePath,
      "PATH" to "$usr/bin:/system/bin",
      "LD_LIBRARY_PATH" to "$usr/lib",
      "PREFIX" to usr,
      "SHELL" to "/system/bin/sh",
      "OPENCHAMBER_TERMINAL_SHELL" to bashBinary.absolutePath,
      "TERM" to "xterm-256color",
      "LANG" to "C.UTF-8",
      "SSL_CERT_FILE" to certFile.absolutePath,
      "SSL_CERT_DIR" to certDir.absolutePath,
      "CURL_CA_BUNDLE" to certFile.absolutePath,
      "GIT_EXEC_PATH" to gitExecDir.absolutePath,
      "GIT_SSL_CAINFO" to certFile.absolutePath,
      "XDG_CONFIG_HOME" to File(homeDir, ".config").absolutePath,
      "XDG_DATA_HOME" to File(homeDir, ".local/share").absolutePath,
      "XDG_STATE_HOME" to File(homeDir, ".local/state").absolutePath,
      "XDG_CACHE_HOME" to File(homeDir, ".cache").absolutePath,
      "OPENCODE_DISABLE_AUTOUPDATE" to "true",
      "OPENCODE_DISABLE_FFF" to "1",
      "OPENCODE_DISABLE_FILEWATCHER" to "1",
      "OPENCODE_RIPGREP_PATH" to ripgrepBinary.absolutePath,
      "OPENCODE_PTY_SOCKET_DIR" to ptySocketDir.absolutePath,
      "OPENCHAMBER_DATA_DIR" to dataDir.absolutePath,
      "OPENCHAMBER_OPENCODE_CWD" to workspaceDir.absolutePath,
      "OPENCHAMBER_PACKAGE_MANAGER" to "npm",
      "OPENCHAMBER_VAPID_SUBJECT" to VAPID_SUBJECT,
      "npm_config_cache" to npmCacheDir.absolutePath,
      "npm_config_update_notifier" to "false",
    )
    env.putAll(extra)
    val speechPresent = speechEnginePresent()
    if (speechPresent && env["SPEECH_ENGINE_DIR"].isNullOrBlank()) {
      env["SPEECH_ENGINE_DIR"] = speechDir.absolutePath
    }
    val requiredNodeOptions = buildList {
      // OpenChamber's Node dependency graph still calls util._extend on Node 24.
      add(NODE_DEPRECATION_WARNING_FLAG)
      add("--require=${runtimePreloadFile.absolutePath}")
      if (speechPresent) add("--require=${speechPreloadFile.absolutePath}")
    }
    val existingNodeOptions = env["NODE_OPTIONS"]?.trim().orEmpty()
    val existingTokens = existingNodeOptions.split(NODE_OPTION_SEPARATOR).filter { it.isNotEmpty() }
    val missingOptions = requiredNodeOptions.filterNot { it in existingTokens }
    env["NODE_OPTIONS"] = (missingOptions + listOfNotNull(existingNodeOptions.takeIf { it.isNotEmpty() }))
      .joinToString(" ")
    return env
  }

  private companion object {
    const val NODE_DEPRECATION_WARNING_FLAG = "--disable-warning=DEP0060"
    const val VAPID_SUBJECT = "mailto:pocketchamber@localhost"
    const val SHELL_RC_BEGIN = "# >>> terminal prompt >>>"
    const val SHELL_RC_END = "# <<< terminal prompt <<<"
    val SHELL_RC_BLOCK = listOf(
      SHELL_RC_BEGIN,
      "if [ -r \"\$HOME/../terminal_prompt.sh\" ]; then",
      "  . \"\$HOME/../terminal_prompt.sh\"",
      "fi",
      SHELL_RC_END,
    ).joinToString("\n")
    val NODE_OPTION_SEPARATOR = Regex("\\s+")
  }
}
