package me.yoganata.pocketchamber.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerRestartPolicyTest {
  @Test
  fun allowsOnlyThreeAutomaticRestarts() {
    assertTrue(ServerRestartPolicy.canRestart(0))
    assertTrue(ServerRestartPolicy.canRestart(1))
    assertTrue(ServerRestartPolicy.canRestart(2))
    assertFalse(ServerRestartPolicy.canRestart(3))
    assertFalse(ServerRestartPolicy.canRestart(4))
  }

  @Test
  fun backsOffExponentiallyWithCap() {
    assertEquals(1000L, ServerRestartPolicy.backoffMs(1))
    assertEquals(2000L, ServerRestartPolicy.backoffMs(2))
    assertEquals(4000L, ServerRestartPolicy.backoffMs(3))
    assertEquals(8000L, ServerRestartPolicy.backoffMs(4))
    assertEquals(8000L, ServerRestartPolicy.backoffMs(40))
  }

  @Test(expected = IllegalArgumentException::class)
  fun rejectsInvalidArguments() {
    ServerRestartPolicy.canRestart(-1)
  }
}
