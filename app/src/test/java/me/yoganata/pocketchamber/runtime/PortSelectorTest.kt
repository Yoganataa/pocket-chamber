package me.yoganata.pocketchamber.runtime

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PortSelectorTest {
  private val selector = PortSelector(3000..3002)

  @Test
  fun prefersFreePreferredPort() {
    assertEquals(PortSelector.Result.Available(3000), selector.select(3000) { true })
  }

  @Test
  fun fallsForwardOnPortConflict() {
    val busy = setOf(3000)
    assertEquals(PortSelector.Result.Available(3001), selector.select(3000) { it !in busy })
  }

  @Test
  fun skipsBusyPortsAndExhausts() {
    val busy = setOf(3000, 3001)
    assertEquals(PortSelector.Result.Available(3002), selector.select(3000) { it !in busy })
    assertEquals(PortSelector.Result.Exhausted, selector.select(3000) { false })
  }

  @Test
  fun returnsNonRangePreferredPortWhenFree() {
    assertEquals(PortSelector.Result.Available(80), selector.select(80) { true })
  }

  @Test
  fun probeDetectsActiveLoopbackListenerAndFreePort() {
    val occupied = ServerSocket()
    occupied.use { listener ->
      listener.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
      assertFalse(PortSelector.isLoopbackPortFree(listener.localPort))
    }
    val released = ServerSocket()
    released.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
    val port = released.localPort
    released.close()
    assertTrue(PortSelector.isLoopbackPortFree(port))
  }
}
