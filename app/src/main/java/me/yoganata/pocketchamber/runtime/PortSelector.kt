package me.yoganata.pocketchamber.runtime

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket

/**
 * Selects a loopback port for the OpenChamber server. The preferred port is used when free;
 * conflicts fall forward to the next free port in the range.
 */
class PortSelector(
  private val range: IntRange = DEFAULT_RANGE,
) {
  init {
    require(!range.isEmpty()) { "Port range must not be empty" }
  }

  sealed interface Result {
    data class Available(val port: Int) : Result
    data object Exhausted : Result
  }

  fun select(
    preferred: Int,
    isAvailable: (Int) -> Boolean,
  ): Result {
    if (preferred in 1..65535 && isAvailable(preferred)) {
      return Result.Available(preferred)
    }
    for (port in range) {
      if (port == preferred) continue
      if (isAvailable(port)) return Result.Available(port)
    }
    return Result.Exhausted
  }

  companion object {
    const val DEFAULT_PREFERRED_PORT = 3000
    val DEFAULT_RANGE: IntRange = 3000..3099

    fun isLoopbackPortFree(port: Int): Boolean {
      val socket = ServerSocket()
      return try {
        // Allow rebinding the preferred port while old client sockets are in TIME_WAIT after
        // a server crash. SO_REUSEADDR still refuses to bind over an active listener.
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 1)
        true
      } catch (e: java.io.IOException) {
        false
      } finally {
        try {
          socket.close()
        } catch (e: java.io.IOException) {
          // Closing a probe socket after bind failure has no effect on the result.
        }
      }
    }
  }
}
