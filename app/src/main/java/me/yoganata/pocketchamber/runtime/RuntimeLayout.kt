package me.yoganata.pocketchamber.runtime

import android.content.Context
import java.io.File

class RuntimeLayout(filesRoot: File) {
  constructor(context: Context) : this(context.filesDir)

  val filesRoot: File = filesRoot

  val runtimeDir: File = File(filesRoot, "runtime")
  val usrDir: File = File(runtimeDir, "usr")
  val stagingDir: File = File(runtimeDir, "usr.staging")
  val usrBackupDir: File = File(runtimeDir, "usr.previous")
  val binDir: File = File(usrDir, "bin")
  val libDir: File = File(usrDir, "lib")
  val certFile: File = File(usrDir, "etc/tls/cert.pem")
  val nodeBinary: File = File(binDir, "node")
  val opencodeBinary: File = File(binDir, "opencode")
  val npmCli: File = File(usrDir, "lib/node_modules/npm/bin/npm-cli.js")
  val gitExecDir: File = File(usrDir, "libexec/git-core")

  val homeDir: File = File(runtimeDir, "home")
  val appDir: File = File(runtimeDir, "openchamber")
  val appStagingDir: File = File(runtimeDir, "openchamber.staging")
  val appBackupDir: File = File(runtimeDir, "openchamber.previous")
  val customStagingDir: File = File(runtimeDir, "custom.staging")
  val dataDir: File = File(runtimeDir, "openchamber-data")
  val tmpDir: File = File(runtimeDir, "tmp")
  val cacheDir: File = File(runtimeDir, "cache")
  val debCacheDir: File = File(cacheDir, "debs")
  val npmCacheDir: File = File(cacheDir, "npm")
  val customCacheDir: File = File(cacheDir, "custom")
  val speechCacheDir: File = File(cacheDir, "speech")

  /** User projects live outside the reinstallable runtime so reinstalls keep them. */
  val workspaceDir: File = File(filesRoot, "workspace")

  /** Local speech engine files live outside the reinstallable runtime so reinstalls keep them. */
  val speechDir: File = File(filesRoot, "speech")
  val speechStagingDir: File = File(filesRoot, "speech.staging")
  val speechBackupDir: File = File(filesRoot, "speech.previous")
  val speechPreloadFile: File = File(speechDir, "preload.cjs")
  val speechMarker: File = File(speechDir, ".installed")

  val openChamberCli: File = File(appDir, "node_modules/@openchamber/web/build/bin/cli.js")
  val termuxMarker: File = File(runtimeDir, ".termux-installed")
  val openChamberMarker: File = File(runtimeDir, ".openchamber-installed")
  val customMarker: File = File(runtimeDir, ".custom-runtime-installed")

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
      speechCacheDir,
      workspaceDir,
    )
    dirs.forEach(::ensureDir)
  }

  fun ensureDir(dir: File) {
    if (dir.isDirectory) return
    if (!dir.mkdirs() && !dir.isDirectory) {
      throw RuntimeFailure("storage", "Unable to create directory: ${dir.absolutePath}")
    }
  }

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
      "PATH" to "$usr/bin:/system/bin:/system/xbin",
      "LD_LIBRARY_PATH" to "$usr/lib",
      "PREFIX" to usr,
      "SHELL" to "/system/bin/sh",
      "TERM" to "xterm-256color",
      "LANG" to "C.UTF-8",
      "SSL_CERT_FILE" to certFile.absolutePath,
      "CURL_CA_BUNDLE" to certFile.absolutePath,
      "GIT_EXEC_PATH" to gitExecDir.absolutePath,
      "GIT_SSL_CAINFO" to certFile.absolutePath,
      "XDG_CONFIG_HOME" to File(homeDir, ".config").absolutePath,
      "XDG_DATA_HOME" to File(homeDir, ".local/share").absolutePath,
      "XDG_STATE_HOME" to File(homeDir, ".local/state").absolutePath,
      "XDG_CACHE_HOME" to File(homeDir, ".cache").absolutePath,
      "OPENCODE_DISABLE_AUTOUPDATE" to "true",
      "OPENCODE_BINARY" to opencodeBinary.absolutePath,
      "OPENCHAMBER_DATA_DIR" to dataDir.absolutePath,
      "OPENCHAMBER_OPENCODE_CWD" to workspaceDir.absolutePath,
      "OPENCHAMBER_PACKAGE_MANAGER" to "npm",
      "npm_config_cache" to npmCacheDir.absolutePath,
      "npm_config_update_notifier" to "false",
    )
    env.putAll(extra)
    if (speechEnginePresent()) {
      if (env["SPEECH_ENGINE_DIR"].isNullOrBlank()) {
        env["SPEECH_ENGINE_DIR"] = speechDir.absolutePath
      }
      val requireFlag = "--require=${speechPreloadFile.absolutePath}"
      val existing = env["NODE_OPTIONS"]?.trim().orEmpty()
      env["NODE_OPTIONS"] = when {
        existing.isEmpty() -> requireFlag
        existing.split(Regex("\\s+")).contains(requireFlag) -> existing
        else -> "$requireFlag $existing"
      }
    }
    return env
  }
}
