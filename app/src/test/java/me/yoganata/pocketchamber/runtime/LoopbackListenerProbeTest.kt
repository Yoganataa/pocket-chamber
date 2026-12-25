package me.yoganata.pocketchamber.runtime

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoopbackListenerProbeTest {
  @Test
  fun detectsListeningLoopbackPortAndClosedPort() = runBlocking {
    val probe = LoopbackListenerProbe()
    val listener = ServerSocket()
    listener.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
    val port = listener.localPort
    try {
      assertTrue(probe.isListening(port))
    } finally {
      listener.close()
    }
    assertFalse(probe.isListening(port))
  }
}
