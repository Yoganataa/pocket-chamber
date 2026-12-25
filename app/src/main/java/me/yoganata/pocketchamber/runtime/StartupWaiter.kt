package me.yoganata.pocketchamber.runtime

import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal sealed interface StartupResult {
  data class Ready(val snapshot: HealthSnapshot) : StartupResult
  data class Exited(val exitCode: Int) : StartupResult
  data class TimedOut(val summary: String) : StartupResult
  data class Insecure(val summary: String) : StartupResult
}

/**
 * Waits for the launched server to accept loopback connections before polling /health, so a
 * process that is still booting does not produce a stream of failed health-check attempts.
 */
internal class StartupWaiter(
  private val port: Int,
  private val isAlive: () -> Boolean,
  private val exitCode: () -> Int,
  private val isListening: suspend (Int) -> Boolean,
  private val probeHealth: suspend (Int) -> HealthResult,
  private val onConnecting: (Int) -> Unit,
  private val onLog: (String) -> Unit,
  private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
  private val initialIntervalMs: Long = DEFAULT_INITIAL_INTERVAL_MS,
  private val maxIntervalMs: Long = DEFAULT_MAX_INTERVAL_MS,
  private val now: () -> Long = System::currentTimeMillis,
  private val waitFor: suspend (Long) -> Unit = { delay(it) },
) {
  init {
    require(port in 1..65535) { "Invalid TCP port $port" }
    require(timeoutMs > 0) { "timeoutMs must be positive" }
    require(initialIntervalMs > 0) { "initialIntervalMs must be positive" }
    require(maxIntervalMs >= initialIntervalMs) {
      "maxIntervalMs must be at least initialIntervalMs"
    }
  }

  suspend fun await(): StartupResult {
    var attempt = 0
    var intervalMs = initialIntervalMs
    val deadline = now() + timeoutMs
    var lastLogged = ""
    var lastFailure = ""
    var waitingForListener = true
    while (true) {
      coroutineContext.ensureActive()
      if (!isAlive()) {
        return StartupResult.Exited(exitCode())
      }
      if (waitingForListener) {
        if (isListening(port)) {
          waitingForListener = false
          intervalMs = initialIntervalMs
          onLog("[health] OpenChamber is listening on 127.0.0.1:$port; checking /health")
        } else {
          lastFailure = "server is not listening on 127.0.0.1:$port"
          if (lastFailure != lastLogged) {
            lastLogged = lastFailure
            onLog("[server] Waiting for OpenChamber to listen on 127.0.0.1:$port")
          }
          if (now() + intervalMs > deadline) {
            return StartupResult.TimedOut(lastFailure)
          }
          waitFor(intervalMs)
          intervalMs = nextInterval(intervalMs)
          continue
        }
      }
      attempt++
      onConnecting(attempt)
      when (val result = probeHealth(port)) {
        is HealthResult.Healthy -> return StartupResult.Ready(result.snapshot)
        is HealthResult.Insecure -> return StartupResult.Insecure(result.summary)
        is HealthResult.NotReady -> {
          val description = if (result.code != null) {
            "HTTP ${result.code}: ${result.summary}"
          } else {
            "connection failed: ${result.summary}"
          }
          lastFailure = description
          if (description != lastLogged) {
            lastLogged = description
            onLog("[health] Waiting for OpenChamber: $description")
          }
        }
      }
      if (now() + intervalMs > deadline) {
        return StartupResult.TimedOut(lastFailure.ifBlank { "no response from /health" })
      }
      waitFor(intervalMs)
      intervalMs = nextInterval(intervalMs)
    }
  }

  private fun nextInterval(currentMs: Long): Long =
    (currentMs + currentMs / 2).coerceAtMost(maxIntervalMs)

  companion object {
    const val DEFAULT_TIMEOUT_MS = 120_000L
    const val DEFAULT_INITIAL_INTERVAL_MS = 500L
    const val DEFAULT_MAX_INTERVAL_MS = 2_500L
  }
}
