package me.yoganata.pocketchamber.runtime

import android.content.Context
import android.util.Log
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.yoganata.pocketchamber.web.LocalPushService

class ServerEngine(
  context: Context,
  private val preferences: EnginePreferences = EnginePreferences(context),
  private val pushService: LocalPushService? = null,
) {
  private val appContext = context.applicationContext
  private val layout = RuntimeLayout(appContext)
  private val redactor = SecretRedactor()
  private val logStore = LogStore(
    capacity = MAX_LOG_LINES,
    redactor = redactor,
    mirror = { rendered -> Log.d(LOG_TAG, rendered.take(LOG_MIRROR_CHARS)) },
  )
  private val installer = RuntimeInstaller(appContext, layout)
  private val secretStore = KeystoreSecretStore(appContext) { warning ->
    logStore.appendSystem("[secrets] $warning")
  }
  private val executor = ProcessExecutor(layout.tmpDir, logStore::append)
  private val healthProbe = HealthProbe()
  private val machine = EngineStateMachine(
    if (installer.isRuntimePresentQuick()) EngineState.Stopped else EngineState.NotInstalled,
  )

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val controlLock = Any()
  private var activeJob: Job? = null
  @Volatile
  private var stopRequested = false

  val state: StateFlow<EngineState> = machine.state
  val logs: StateFlow<List<LogLine>> = logStore.lines

  fun start() {
    synchronized(controlLock) {
      if (activeJob?.isActive == true) return
      stopRequested = false
      activeJob = scope.launch { runPipeline(forceReinstall = false) }
    }
  }

  fun reinstall() {
    replacePipeline(forceReinstall = true)
  }

  fun restart() {
    replacePipeline(restartOnly = true)
  }

  fun installCustomRuntime(url: String, sha256: String) {
    replacePipeline(customRuntime = CustomRuntimeRequest(url = url, sha256 = sha256))
  }

  /** Rotates the Keystore UI password; an active server keeps the old password until [restart]. */
  fun resetUiPassword() {
    secretStore.resetUiPassword()
    logSystem("[secrets] UI password rotated; restart the server to apply it.")
  }

  /** Signs into the loopback UI without exposing the stored password to the WebView or URLs. */
  fun authenticateWebSession(port: Int): WebAuthResult =
    WebSessionAuth.login(port, secretStore.uiPassword())

  private fun replacePipeline(
    forceReinstall: Boolean = false,
    customRuntime: CustomRuntimeRequest? = null,
    restartOnly: Boolean = false,
  ) {
    synchronized(controlLock) {
      stopRequested = false
      val previous = activeJob?.takeIf { it.isActive }
      previous?.cancel()
      val job = scope.launch(start = CoroutineStart.LAZY) {
        try {
          previous?.join()
        } catch (e: CancellationException) {
          if (stopRequested) {
            logSystem("[engine] Stopped.")
            machine.stopped()
            return@launch
          }
          throw e
        }
        runPipeline(
          forceReinstall = forceReinstall,
          customRuntime = customRuntime,
          restartOnly = restartOnly,
          isRestart = previous != null,
        )
      }
      activeJob = job
      job.start()
    }
  }

  fun stop() {
    synchronized(controlLock) {
      stopRequested = true
      activeJob?.cancel()
    }
  }

  fun clearLogs() {
    logStore.clear()
  }

  /** Adds a host-side status line to the bounded, redacted log panel. */
  fun appendSystemLog(text: String) {
    logSystem(text)
  }

  /** Surfaces non-fatal UI-side failures (for example a settings write failure) in the log panel. */
  fun reportWarning(step: String, message: String, hint: String? = null) {
    log(LogSource.STDERR, "[warning:$step] $message")
    if (hint != null) logSystem("[hint] $hint")
  }

  fun close() {
    stop()
    scope.cancel()
  }

  private suspend fun runPipeline(
    forceReinstall: Boolean,
    customRuntime: CustomRuntimeRequest? = null,
    restartOnly: Boolean = false,
    isRestart: Boolean = false,
  ) {
    try {
      layout.ensureBaseDirectories()
      if (restartOnly) {
        logSystem(if (isRestart) "[engine] Restarting server…" else "[engine] Starting server…")
        if (!installer.isRuntimePresentQuick()) {
          throw RuntimeFailure(
            "install",
            "Runtime is not installed.",
            "Set up the workspace before starting the server.",
          )
        }
        machine.startingServer()
      } else {
        machine.installing(
          stage = InstallStage.PREPARING,
          percent = null,
          doneBytes = 0,
          totalBytes = 0,
          detail = when {
            customRuntime != null -> "Validating custom runtime URL and SHA-256"
            forceReinstall -> "Preparing runtime reinstall"
            else -> "Checking installed runtime"
          },
        )
        logSystem("[engine] Starting runtime…")

        var runtimeChanged: Boolean
        if (customRuntime != null) {
          installCustomRuntimeBundle(customRuntime)
          runtimeChanged = true
        } else {
          if (forceReinstall) {
            installer.prepareReinstall(::logSystem)
          }

          coroutineContext.ensureActive()
          val lockSha = installer.bundledLockSha256()
          val customInstalled = !forceReinstall && installer.isCustomRuntimeInstalled()
          val needTermux = forceReinstall || (!customInstalled && !installer.isTermuxInstalled())
          val needOpenChamber = forceReinstall || (!customInstalled && !installer.isOpenChamberInstalled(lockSha))
          runtimeChanged = needTermux || needOpenChamber
          if (runtimeChanged) {
            val existingBytes =
              (if (needTermux && !forceReinstall) installer.existingRuntimeBytes() else 0L) +
                (if (needOpenChamber && !forceReinstall) installer.existingOpenChamberBytes() else 0L)
            installer.ensureFreeSpace(::logSystem, existingBytes)
            if (needTermux) installTermux()
            if (needOpenChamber) installOpenChamberPackages(lockSha)
          } else if (customInstalled) {
            logSystem("[install] Custom runtime installed; skipping installation")
          } else {
            logSystem("[install] Runtime already installed; skipping installation")
          }
        }

        coroutineContext.ensureActive()
        machine.startingServer()
        if (runtimeChanged) verifyRuntimeVersions()
      }
      val uiPassword = secretStore.uiPassword()
      val openCodePassword = secretStore.openCodePassword()
      redactor.register(uiPassword)
      redactor.register(openCodePassword)
      serveWithRestarts(uiPassword, openCodePassword)
      if (stopRequested) {
        logSystem("[engine] Stopped.")
        machine.stopped()
      }
    } catch (e: CancellationException) {
      if (stopRequested) {
        logSystem("[engine] Stopped.")
        machine.stopped()
      } else {
        logSystem("[engine] Previous run cancelled for restart.")
      }
      if (!stopRequested) throw e
    } catch (e: RuntimeFailure) {
      log(LogSource.STDERR, "[failed:${e.step}] ${e.message ?: "Unknown failure"}")
      e.hint?.let { logSystem("[hint] $it") }
      machine.error(e.step, e.message?.takeIf { it.isNotBlank() } ?: "Unknown failure", e.hint)
    } catch (e: Throwable) {
      val message = "${e::class.java.simpleName}: ${e.message ?: "no message"}"
      log(LogSource.STDERR, "[failed:unexpected] $message")
      machine.error("unexpected", message, "Review the log output above and tap Retry.")
    }
  }

  private suspend fun installCustomRuntimeBundle(request: CustomRuntimeRequest) {
    installer.installCustomRuntime(
      url = request.url,
      userSha256 = request.sha256,
      onDownloadProgress = { done, total ->
        val hasTotal = total > done
        val detail = if (hasTotal) {
          "${FileTrees.formatMegabytes(done)} / ${FileTrees.formatMegabytes(total)}"
        } else {
          "${FileTrees.formatMegabytes(done)} downloaded"
        }
        machine.updateInstallProgress(
          stage = InstallStage.DOWNLOADING_RUNTIME,
          percent = if (hasTotal) percent(done, total) else null,
          doneBytes = done,
          totalBytes = if (hasTotal) total else 0L,
          detail = detail,
        )
      },
      onExtractStart = {
        machine.installing(
          InstallStage.EXTRACTING_RUNTIME,
          percent = null,
          doneBytes = 0,
          totalBytes = 0,
          detail = "Extracting custom runtime bundle",
        )
      },
      onRelocateStart = {
        machine.installing(
          InstallStage.RELOCATING_RUNTIME,
          percent = null,
          doneBytes = 0,
          totalBytes = 0,
          detail = "Relocating runtime paths",
        )
      },
      onCleanupStart = {
        machine.installing(
          InstallStage.CLEANING_UP,
          percent = null,
          doneBytes = 0,
          totalBytes = 0,
          detail = "Clearing custom runtime download cache",
        )
      },
      onLog = ::logSystem,
    )
  }

  private suspend fun installTermux() {
    val packages = TermuxPackages.all
    val installedPrefix = LongArray(packages.size + 1)
    for (index in packages.indices) {
      installedPrefix[index + 1] = installedPrefix[index] + packages[index].installedKb * 1024L
    }
    val installedTotal = installedPrefix.last()
    logSystem(
      "[install] Installing Termux runtime (${packages.size} pinned packages, " +
        "${FileTrees.formatMegabytes(TermuxPackages.totalDownloadBytes)} download)",
    )
    machine.installing(
      InstallStage.DOWNLOADING_RUNTIME,
      0,
      0,
      TermuxPackages.totalDownloadBytes,
      "0 / ${packages.size} packages",
    )
    installer.installTermux(
      onPackageDownload = { index, total, pkg ->
        if (index == 0 || index == total - 1 || (index + 1) % 10 == 0) {
          logSystem("[install] Downloading package ${index + 1}/$total: ${pkg.name} ${pkg.version}")
        }
      },
      onDownloadBytes = { done, total ->
        machine.updateInstallProgress(
          InstallStage.DOWNLOADING_RUNTIME,
          percent(done, total),
          done,
          total,
          "${FileTrees.formatMegabytes(done)} / ${FileTrees.formatMegabytes(total)}",
        )
      },
      onExtractStart = { index, total, pkg ->
        if (index == 0 || index == total - 1 || (index + 1) % 10 == 0) {
          logSystem("[install] Extracting package ${index + 1}/$total: ${pkg.name} ${pkg.version}")
        }
        machine.updateInstallProgress(
          InstallStage.EXTRACTING_RUNTIME,
          percent(index.toLong(), total.toLong()),
          installedPrefix[index],
          installedTotal,
          "${index + 1}/$total packages",
        )
      },
      onExtractDone = { index, total ->
        machine.updateInstallProgress(
          InstallStage.EXTRACTING_RUNTIME,
          percent((index + 1).toLong(), total.toLong()),
          installedPrefix[index + 1],
          installedTotal,
          "${index + 1}/$total packages",
        )
      },
      onRelocateStart = {
        machine.installing(
          InstallStage.RELOCATING_RUNTIME,
          null,
          0,
          0,
          "Rewriting Termux prefix in text files",
        )
      },
      onLog = ::logSystem,
    )
  }

  private suspend fun installOpenChamberPackages(lockSha256: String) {
    logSystem("[install] Installing OpenChamber from pinned package-lock.json (lifecycle scripts disabled)")
    machine.installing(
      InstallStage.INSTALLING_OPENCHAMBER,
      null,
      0,
      0,
      "npm ci · $OPENCHAMBER_PACKAGE_COUNT packages · this can take a few minutes",
    )
    installer.installOpenChamber(
      lockSha256 = lockSha256,
      runCommand = { spec -> executor.run(spec) },
      onLog = ::logSystem,
    )
    installer.markOpenChamberInstalled(lockSha256)
    machine.installing(InstallStage.CLEANING_UP, null, 0, 0, "Clearing download caches")
    installer.cleanupCaches(::logSystem)
  }

  private suspend fun verifyRuntimeVersions() {
    runVersionCommand("node --version", listOf(layout.nodeBinary.absolutePath, "--version"), layout.homeDir)
    runVersionCommand(
      "opencode --version",
      listOf(layout.opencodeBinary.absolutePath, "--version"),
      layout.homeDir,
    )
    runVersionCommand(
      "openchamber --version",
      listOf(layout.nodeBinary.absolutePath, layout.openChamberCli.absolutePath, "--version"),
      layout.appDir,
    )
  }

  private suspend fun runVersionCommand(label: String, command: List<String>, workingDir: File) {
    val exitCode = executor.run(
      CommandSpec(
        command = command,
        workingDir = workingDir,
        environment = layout.environment(),
        label = label,
      ),
    )
    if (exitCode != 0) {
      throw RuntimeFailure(
        "verify",
        "$label exited with code $exitCode.",
        "The runtime appears incomplete; tap Reinstall runtime and retry.",
      )
    }
  }

  private suspend fun serveWithRestarts(uiPassword: String, openCodePassword: String) {
    val pushCertificate = startLocalPush()
    var restarts = 0
    try {
      while (true) {
        coroutineContext.ensureActive()
        machine.startingServer()
        val outcome = runServerAttempt(uiPassword, openCodePassword, pushCertificate)
        if (stopRequested) return
        when (outcome) {
          is ServerOutcome.Insecure -> throw RuntimeFailure(
            "security",
            "OpenCode is not password-protected: ${outcome.summary}",
            "Refusing to run an unsecured local server. Review the log above.",
          )
          is ServerOutcome.Exited -> {
            val phase = if (outcome.duringStartup) " before becoming healthy" else ""
            val cause = "OpenChamber exited unexpectedly with code ${outcome.exitCode}$phase."
            scheduleRestart(
              restartsSoFar = restarts,
              step = "server",
              cause = cause,
              hint = "Review the server output above; a port conflict or native module failure may be the cause.",
            )
            restarts++
          }
          is ServerOutcome.TimedOut -> {
            val cause =
              "OpenChamber did not report ready within ${HEALTH_TIMEOUT_MS / 1000}s (${outcome.summary})."
            scheduleRestart(
              restartsSoFar = restarts,
              step = "health",
              cause = cause,
              hint = "Review the log above; OpenCode may still be starting or a native module failed.",
            )
            restarts++
          }
          is ServerOutcome.Unhealthy -> {
            val cause = if (outcome.timedOut) {
              "OpenChamber health checks timed out ${outcome.checks} times in a row (${outcome.summary})."
            } else {
              "OpenChamber health checks failed ${outcome.checks} times in a row (${outcome.summary})."
            }
            scheduleRestart(
              restartsSoFar = restarts,
              step = "health",
              cause = cause,
              hint = "The server stopped responding on loopback and was restarted.",
            )
            restarts++
          }
        }
      }
    } finally {
      stopLocalPush()
    }
  }

  private fun startLocalPush(): File? {
    val service = pushService ?: return null
    return try {
      if (!service.isRunning()) service.start()
      service.certificateFile()?.also { certificate ->
        logSystem("[push] Local push endpoint ready (TLS certificate ${certificate.name})")
      }
    } catch (error: Exception) {
      logSystem("[push] Local push endpoint unavailable: ${error.message ?: error::class.java.simpleName}")
      null
    }
  }

  private fun stopLocalPush() {
    try {
      pushService?.stop()
    } catch (error: Exception) {
      Log.w(LOG_TAG, "Unable to stop the local push endpoint", error)
    }
  }

  private suspend fun scheduleRestart(
    restartsSoFar: Int,
    step: String,
    cause: String,
    hint: String,
  ) {
    logSystem("[server] $cause")
    if (!ServerRestartPolicy.canRestart(restartsSoFar)) {
      throw RuntimeFailure(
        step,
        "$cause Gave up after $restartsSoFar automatic restart(s).",
        "$hint Tap Retry to start a new server session.",
      )
    }
    val attempt = restartsSoFar + 1
    val backoffMs = ServerRestartPolicy.backoffMs(attempt)
    machine.startingServer()
    logSystem(
      "[server] Restarting automatically (attempt $attempt/" +
        "${ServerRestartPolicy.MAX_AUTOMATIC_RESTARTS}) in ${backoffMs}ms",
    )
    delay(backoffMs)
  }

  private suspend fun runServerAttempt(
    uiPassword: String,
    openCodePassword: String,
    pushCertificate: File?,
  ): ServerOutcome {
    val port = choosePort()
    val environment = layout.environment(
      buildMap {
        put("OPENCHAMBER_HOST", "127.0.0.1")
        put("OPENCHAMBER_OPENCODE_HOSTNAME", "127.0.0.1")
        put("OPENCHAMBER_UI_PASSWORD", uiPassword)
        put("OPENCODE_SERVER_PASSWORD", openCodePassword)
        if (pushCertificate != null) {
          put("NODE_EXTRA_CA_CERTS", pushCertificate.absolutePath)
        }
      },
    )
    val spec = CommandSpec(
      command = listOf(
        layout.nodeBinary.absolutePath,
        layout.openChamberCli.absolutePath,
        "serve",
        "--foreground",
        "--port",
        port.toString(),
        "--host",
        "127.0.0.1",
      ),
      workingDir = layout.homeDir,
      environment = environment,
      label = "openchamber serve --port $port --host 127.0.0.1",
    )
    logSystem("[server] Launching OpenChamber on 127.0.0.1:$port")
    val managed = executor.start(spec)
    val readers = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val readerJobs = executor.attachReaders(readers, managed)
    try {
      val snapshot = when (val startup = awaitStartup(port, managed)) {
        is Startup.Exited -> return ServerOutcome.Exited(startup.exitCode, duringStartup = true)
        is Startup.TimedOut -> return ServerOutcome.TimedOut(startup.summary)
        is Startup.Insecure -> return ServerOutcome.Insecure(startup.summary)
        is Startup.Ready -> startup.snapshot
      }
      machine.ready(
        port = port,
        openCodePort = snapshot.openCodePort,
        openChamberVersion = snapshot.openChamberVersion,
        secure = snapshot.openCodeSecureConnection,
      )
      logSystem(
        "[server] Ready: OpenChamber ${snapshot.openChamberVersion} · OpenCode ready on " +
          "127.0.0.1:${snapshot.openCodePort} · secure=${snapshot.openCodeSecureConnection} · " +
          "auth=${snapshot.openCodeAuthSource ?: "custom"}",
      )
      return monitorReady(port, managed)
    } finally {
      executor.terminate(managed)
      withContext(NonCancellable) {
        withTimeoutOrNull(READER_DRAIN_TIMEOUT_MS) { readerJobs.joinAll() }
      }
      readers.cancel()
    }
  }

  private suspend fun awaitStartup(port: Int, managed: ManagedProcess): Startup {
    var attempt = 1
    var intervalMs = INITIAL_HEALTH_INTERVAL_MS
    val deadline = System.currentTimeMillis() + HEALTH_TIMEOUT_MS
    var lastLogged = ""
    var lastFailure = ""
    while (true) {
      coroutineContext.ensureActive()
      if (!managed.process.isAlive) {
        return Startup.Exited(exitCode(managed.process))
      }
      machine.connecting(attempt)
      when (val result = healthProbe.probe(port)) {
        is HealthResult.Healthy -> return Startup.Ready(result.snapshot)
        is HealthResult.Insecure -> return Startup.Insecure(result.summary)
        is HealthResult.NotReady -> {
          val description = if (result.code != null) {
            "HTTP ${result.code}: ${result.summary}"
          } else {
            "connection failed: ${result.summary}"
          }
          lastFailure = description
          if (description != lastLogged) {
            lastLogged = description
            logSystem("[health] Waiting for OpenChamber: $description")
          }
        }
      }
      val now = System.currentTimeMillis()
      if (now + intervalMs > deadline) {
        return Startup.TimedOut(lastFailure.ifBlank { "no response from /health" })
      }
      delay(intervalMs)
      intervalMs = (intervalMs * 3 / 2).coerceAtMost(MAX_HEALTH_INTERVAL_MS)
      attempt++
    }
  }

  private suspend fun monitorReady(port: Int, managed: ManagedProcess): ServerOutcome {
    val policy = HealthMonitorPolicy()
    var nextCheckAt = System.currentTimeMillis() + HEALTH_MONITOR_INTERVAL_MS
    while (true) {
      coroutineContext.ensureActive()
      if (!managed.process.isAlive) {
        return ServerOutcome.Exited(exitCode(managed.process), duringStartup = false)
      }
      val now = System.currentTimeMillis()
      if (now >= nextCheckAt) {
        nextCheckAt = now + HEALTH_MONITOR_INTERVAL_MS
        when (val result = healthProbe.probe(port)) {
          is HealthResult.Healthy -> {
            policy.onHealthy()?.let { recovered ->
              logSystem("[health] Recovered after $recovered failed check(s)")
            }
          }
          is HealthResult.Insecure -> return ServerOutcome.Insecure(result.summary)
          is HealthResult.NotReady -> {
            val detail = if (result.code != null) "HTTP ${result.code}: ${result.summary}" else result.summary
            when (val decision = policy.onFailure(result.timedOut)) {
              is HealthMonitorPolicy.Outcome.Tolerated -> {
                if (decision.failures == decision.stalls) {
                  logSystem("[health] Stall check ${decision.stalls}/${policy.maxStalls}: $detail")
                } else {
                  logSystem("[health] Unhealthy check ${decision.failures}/${policy.maxFailures}: $detail")
                }
              }
              is HealthMonitorPolicy.Outcome.Restart -> {
                if (decision.stall) {
                  logSystem("[health] Stall check ${decision.stalls}/${policy.maxStalls}: $detail")
                  return ServerOutcome.Unhealthy(detail, checks = policy.maxStalls, timedOut = true)
                }
                logSystem("[health] Unhealthy check ${decision.failures}/${policy.maxFailures}: $detail")
                return ServerOutcome.Unhealthy(detail, checks = decision.failures, timedOut = false)
              }
            }
          }
        }
      }
      delay(READY_POLL_INTERVAL_MS)
    }
  }

  private fun choosePort(): Int {
    val preferred = preferences.serverPort.value
    if (!EnginePreferences.isValidServerPort(preferred)) {
      throw RuntimeFailure(
        "port",
        "Configured server port $preferred is invalid.",
        "Set a port between ${EnginePreferences.MIN_SERVER_PORT} and ${EnginePreferences.MAX_SERVER_PORT} in Settings.",
      )
    }
    val fallbackEnd = minOf(EnginePreferences.MAX_SERVER_PORT, preferred + 99)
    val fallbackRange = preferred..fallbackEnd
    val selector = PortSelector(fallbackRange)
    return when (
      val result = selector.select(preferred, PortSelector::isLoopbackPortFree)
    ) {
      is PortSelector.Result.Available -> {
        if (result.port != preferred) {
          logSystem("[port] 127.0.0.1:$preferred is in use; using 127.0.0.1:${result.port}")
        }
        result.port
      }
      PortSelector.Result.Exhausted -> throw RuntimeFailure(
        "port",
        "No free loopback port in $fallbackRange.",
        "Close other local servers, or choose another port in Settings, and retry.",
      )
    }
  }

  private fun exitCode(process: Process): Int =
    try {
      process.exitValue()
    } catch (e: IllegalThreadStateException) {
      -1
    }

  private fun percent(done: Long, total: Long): Int? =
    if (total <= 0L) null else ((done.toDouble() / total.toDouble()) * 100.0).toInt().coerceIn(0, 100)

  private fun log(source: LogSource, text: String) {
    logStore.append(source, text)
  }

  private fun logSystem(text: String) {
    logStore.appendSystem(text)
  }

  private sealed interface Startup {
    data class Ready(val snapshot: HealthSnapshot) : Startup
    data class Exited(val exitCode: Int) : Startup
    data class TimedOut(val summary: String) : Startup
    data class Insecure(val summary: String) : Startup
  }

  private data class CustomRuntimeRequest(
    val url: String,
    val sha256: String,
  )

  private sealed interface ServerOutcome {
    data class Exited(val exitCode: Int, val duringStartup: Boolean) : ServerOutcome
    data class TimedOut(val summary: String) : ServerOutcome
    data class Unhealthy(val summary: String, val checks: Int, val timedOut: Boolean) : ServerOutcome
    data class Insecure(val summary: String) : ServerOutcome
  }

  companion object {
    const val DEFAULT_SERVER_PORT = 3000
    private const val LOG_TAG = "RuntimeEngine"
    private const val LOG_MIRROR_CHARS = 1500
    private const val MAX_LOG_LINES = LogStore.DEFAULT_CAPACITY
    private const val OPENCHAMBER_PACKAGE_COUNT = 217
    private const val HEALTH_TIMEOUT_MS = 120_000L
    private const val INITIAL_HEALTH_INTERVAL_MS = 500L
    private const val MAX_HEALTH_INTERVAL_MS = 2500L
    private const val READY_POLL_INTERVAL_MS = 1000L
    private const val HEALTH_MONITOR_INTERVAL_MS = 30_000L
    private const val READER_DRAIN_TIMEOUT_MS = 750L
  }
}
