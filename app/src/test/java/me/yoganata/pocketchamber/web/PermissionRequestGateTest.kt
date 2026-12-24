package me.yoganata.pocketchamber.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionRequestGateTest {
  @Test
  fun launchesOnceAndCompletesEveryQueuedCallback() {
    val gate = PermissionRequestGate()
    val results = mutableListOf<Boolean>()
    var launches = 0

    gate.request({ launches++ }, results::add)
    gate.request({ launches++ }, results::add)

    assertTrue(gate.isPending)
    assertEquals(1, launches)

    gate.complete(true)
    assertFalse(gate.isPending)
    assertEquals(listOf(true, true), results)
  }

  @Test
  fun denialCompletesQueuedCallbacksOnce() {
    val gate = PermissionRequestGate()
    val results = mutableListOf<Boolean>()
    gate.request({}, results::add)

    gate.complete(false)
    gate.complete(true)

    assertEquals(listOf(false), results)
    assertFalse(gate.isPending)
  }

  @Test
  fun launchFailureCompletesWithDenial() {
    val gate = PermissionRequestGate()
    val results = mutableListOf<Boolean>()

    gate.request({ throw IllegalStateException("Activity is not resumed") }, results::add)

    assertEquals(listOf(false), results)
    assertFalse(gate.isPending)
  }

  @Test
  fun clearDropsPendingCallbacksWithoutCompletingThem() {
    val gate = PermissionRequestGate()
    val results = mutableListOf<Boolean>()
    gate.request({}, results::add)

    gate.clear()
    gate.complete(true)

    assertFalse(gate.isPending)
    assertTrue(results.isEmpty())
  }
}
