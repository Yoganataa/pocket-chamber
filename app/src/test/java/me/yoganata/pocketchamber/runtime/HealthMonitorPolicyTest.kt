package me.yoganata.pocketchamber.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthMonitorPolicyTest {
  @Test
  fun nonTimeoutFailuresRestartAtHardLimit() {
    val policy = HealthMonitorPolicy()
    repeat(3) { index ->
      val outcome = policy.onFailure(timedOut = false) as HealthMonitorPolicy.Outcome.Tolerated
      assertEquals(index + 1, outcome.failures)
    }
    val restart = policy.onFailure(timedOut = false) as HealthMonitorPolicy.Outcome.Restart
    assertEquals(4, restart.failures)
    assertEquals(false, restart.stall)
  }

  @Test
  fun pureTimeoutsGetLargerStallBudget() {
    val policy = HealthMonitorPolicy()
    repeat(5) { index ->
      val outcome = policy.onFailure(timedOut = true) as HealthMonitorPolicy.Outcome.Tolerated
      assertEquals(index + 1, outcome.stalls)
    }
    val restart = policy.onFailure(timedOut = true) as HealthMonitorPolicy.Outcome.Restart
    assertEquals(6, restart.stalls)
    assertTrue(restart.stall)
  }

  @Test
  fun mixedFailuresUseHardLimitInsteadOfStallBudget() {
    val policy = HealthMonitorPolicy()
    assertTrue(policy.onFailure(timedOut = true) is HealthMonitorPolicy.Outcome.Tolerated)
    assertTrue(policy.onFailure(timedOut = true) is HealthMonitorPolicy.Outcome.Tolerated)
    assertTrue(policy.onFailure(timedOut = false) is HealthMonitorPolicy.Outcome.Tolerated)
    val restart = policy.onFailure(timedOut = true) as HealthMonitorPolicy.Outcome.Restart
    assertEquals(4, restart.failures)
    assertEquals(1, restart.stalls)
    assertEquals(false, restart.stall)
  }

  @Test
  fun healthyResetsCountersAndReportsRecovery() {
    val policy = HealthMonitorPolicy()
    assertNull(policy.onHealthy())
    assertTrue(policy.onFailure(timedOut = true) is HealthMonitorPolicy.Outcome.Tolerated)
    assertTrue(policy.onFailure(timedOut = true) is HealthMonitorPolicy.Outcome.Tolerated)
    assertEquals(2, policy.onHealthy())
    assertNull(policy.onHealthy())
    assertTrue(policy.onFailure(timedOut = true) is HealthMonitorPolicy.Outcome.Tolerated)
    assertEquals(1, policy.onHealthy())
    repeat(3) {
      assertTrue(policy.onFailure(timedOut = false) is HealthMonitorPolicy.Outcome.Tolerated)
    }
  }

  @Test(expected = IllegalArgumentException::class)
  fun rejectsNonPositiveLimits() {
    HealthMonitorPolicy(maxFailures = 0, maxStalls = 1)
  }
}
