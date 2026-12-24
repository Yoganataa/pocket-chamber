package me.yoganata.pocketchamber.runtime

/**
 * Consecutive-failure policy for a ready server. Read timeouts mean the loopback listener
 * accepted a connection but Node's event loop did not answer; OpenChamber's first update check
 * can cause such stalls on slow hardware, so a pure timeout run gets a larger restart budget
 * than HTTP, payload, or connection failures.
 */
class HealthMonitorPolicy(
  val maxFailures: Int = DEFAULT_MAX_FAILURES,
  val maxStalls: Int = DEFAULT_MAX_STALLS,
) {
  init {
    require(maxFailures > 0) { "maxFailures must be positive" }
    require(maxStalls > 0) { "maxStalls must be positive" }
  }

  private var consecutiveFailures = 0
  private var consecutiveStalls = 0

  sealed interface Outcome {
    data class Tolerated(val failures: Int, val stalls: Int) : Outcome
    data class Restart(val failures: Int, val stalls: Int, val stall: Boolean) : Outcome
  }

  /** Returns the number of consecutive failures that were recovered, or null if already healthy. */
  fun onHealthy(): Int? {
    val recovered = consecutiveFailures
    consecutiveFailures = 0
    consecutiveStalls = 0
    return recovered.takeIf { it > 0 }
  }

  fun onFailure(timedOut: Boolean): Outcome {
    consecutiveFailures++
    if (!timedOut) consecutiveStalls = 0
    if (timedOut) {
      consecutiveStalls++
      val pureStall = consecutiveStalls == consecutiveFailures
      if (pureStall) {
        return if (consecutiveStalls >= maxStalls) {
          Outcome.Restart(consecutiveFailures, consecutiveStalls, stall = true)
        } else {
          Outcome.Tolerated(consecutiveFailures, consecutiveStalls)
        }
      }
    }
    return if (consecutiveFailures >= maxFailures) {
      Outcome.Restart(consecutiveFailures, consecutiveStalls, stall = false)
    } else {
      Outcome.Tolerated(consecutiveFailures, consecutiveStalls)
    }
  }

  companion object {
    const val DEFAULT_MAX_FAILURES = 4
    const val DEFAULT_MAX_STALLS = 6
  }
}
