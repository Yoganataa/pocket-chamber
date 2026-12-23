package me.yoganata.pocketchamber.runtime

/** Restart policy for an unexpectedly exited or unhealthy server. */
object ServerRestartPolicy {
  const val MAX_AUTOMATIC_RESTARTS = 3
  private const val BASE_BACKOFF_MS = 1000L
  private const val MAX_BACKOFF_MS = 8000L

  /** Backoff before the given 1-based automatic restart attempt. */
  fun backoffMs(attempt: Int): Long {
    require(attempt >= 1) { "Restart attempt must be >= 1" }
    val shift = (attempt - 1).coerceAtMost(30)
    return (BASE_BACKOFF_MS shl shift).coerceAtMost(MAX_BACKOFF_MS)
  }

  /** True while another automatic restart is allowed after [restartsSoFar] restarts. */
  fun canRestart(restartsSoFar: Int): Boolean {
    require(restartsSoFar >= 0) { "Restart count must not be negative" }
    return restartsSoFar < MAX_AUTOMATIC_RESTARTS
  }
}
