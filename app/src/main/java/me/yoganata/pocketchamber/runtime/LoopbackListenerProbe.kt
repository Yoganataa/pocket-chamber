package me.yoganata.pocketchamber.runtime

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Checks whether the OpenChamber loopback listener is accepting TCP connections without sending
 * HTTP. A refused connection during startup only means Node is still booting, not that a health
 * check failed.
 */
class LoopbackListenerProbe(
  private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
) {
  init {
    require(connectTimeoutMs > 0) { "connectTimeoutMs must be positive" }
  }

  suspend fun isListening(port: Int): Boolean {
    require(port in 1..65535) { "Invalid TCP port $port" }
    return withContext(Dispatchers.IO) {
      try {
        Socket().use { socket ->
          socket.connect(
            InetSocketAddress(InetAddress.getByName("127.0.0.1"), port),
            connectTimeoutMs,
          )
          true
        }
      } catch (e: IOException) {
        false
      }
    }
  }

  companion object {
    private const val DEFAULT_CONNECT_TIMEOUT_MS = 1_000
  }
}
