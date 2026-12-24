package me.yoganata.pocketchamber.runtime

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HealthProbeTest {
  private fun httpResponse(statusLine: String, body: String, headers: String = ""): ByteArray {
    val bodyBytes = body.toByteArray(Charsets.UTF_8)
    val head = "HTTP/1.1 $statusLine\r\n" +
      "Content-Type: application/json\r\n" +
      "Content-Length: ${bodyBytes.size}\r\n" +
      headers +
      "Connection: close\r\n\r\n"
    return head.toByteArray(Charsets.US_ASCII) + bodyBytes
  }

  private fun probeAgainst(response: ByteArray, probe: suspend (Int) -> HealthResult): HealthResult {
    val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    val serverFailure = arrayOfNulls<Throwable>(1)
    val thread = Thread {
      try {
        server.accept().use { socket ->
          socket.soTimeout = 3000
          val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
          while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
          }
          socket.getOutputStream().use { output ->
            output.write(response)
            output.flush()
          }
        }
      } catch (e: IOException) {
        serverFailure[0] = e
      } finally {
        try {
          server.close()
        } catch (e: IOException) {
          if (serverFailure[0] == null) serverFailure[0] = e
        }
      }
    }
    thread.start()
    val result = try {
      runBlocking { probe(server.localPort) }
    } finally {
      thread.join(3000)
      server.close()
    }
    serverFailure[0]?.let { throw AssertionError("Test HTTP server failed", it) }
    return result
  }

  @Test
  fun probeReadsHealthyLoopbackResponse() {
    val body = """
      {
        "status": "ok",
        "openchamberVersion": "2.11.2",
        "openCodePort": 41234,
        "openCodeRunning": true,
        "isOpenCodeReady": true,
        "openCodeSecureConnection": true,
        "openCodeAuthSource": "user-env"
      }
    """.trimIndent()
    val result = probeAgainst(httpResponse("200 OK", body)) { port -> HealthProbe().probe(port) }
    val healthy = result as HealthResult.Healthy
    assertEquals("ok", healthy.snapshot.status)
    assertEquals(41234, healthy.snapshot.openCodePort)
    assertTrue(healthy.snapshot.openCodeSecureConnection)
  }

  @Test
  fun probeBypassesSystemHttpProxyForLoopback() {
    val body = """{"status":"ok","openCodePort":41234,"openCodeRunning":true,"isOpenCodeReady":true,"openCodeSecureConnection":true}"""
    val proxyPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
    val previous = ProxySelector.getDefault()
    ProxySelector.setDefault(
      object : ProxySelector() {
        override fun select(uri: URI): List<Proxy> =
          listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", proxyPort)))

        override fun connectFailed(uri: URI, sa: SocketAddress, ioe: IOException) {}
      },
    )
    try {
      val result = probeAgainst(httpResponse("200 OK", body)) { port -> HealthProbe().probe(port) }
      assertTrue(result is HealthResult.Healthy)
    } finally {
      ProxySelector.setDefault(previous)
    }
  }

  @Test
  fun probeDoesNotFollowRedirects() {
    val closedPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
    val response = httpResponse(
      "302 Found",
      "",
      "Location: http://127.0.0.1:$closedPort/health\r\n",
    )
    val result = probeAgainst(response) { port -> HealthProbe().probe(port) }
    val notReady = result as HealthResult.NotReady
    assertEquals(302, notReady.code)
  }

  @Test
  fun probeRejectsOversizedHealthBody() {
    val body = "{\"status\":\"ok\",\"padding\":\"" + "x".repeat(70_000) + "\"}"
    val result = probeAgainst(httpResponse("200 OK", body)) { port -> HealthProbe().probe(port) }
    val notReady = result as HealthResult.NotReady
    assertEquals(200, notReady.code)
    assertTrue(notReady.summary.contains("exceeded"))
  }

  @Test
  fun probeMarksReadTimeoutAsStall() {
    val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    val release = CountDownLatch(1)
    val serverFailure = arrayOfNulls<Throwable>(1)
    val thread = Thread {
      try {
        server.accept().use {
          release.await(3, TimeUnit.SECONDS)
        }
      } catch (e: IOException) {
        serverFailure[0] = e
      } finally {
        try {
          server.close()
        } catch (e: IOException) {
          if (serverFailure[0] == null) serverFailure[0] = e
        }
      }
    }
    thread.start()
    val result = try {
      runBlocking {
        HealthProbe(connectTimeoutMs = 1000, readTimeoutMs = 200).probe(server.localPort)
      }
    } finally {
      release.countDown()
      thread.join(3000)
    }
    serverFailure[0]?.let { throw AssertionError("Test HTTP server failed", it) }
    val notReady = result as HealthResult.NotReady
    assertNull(notReady.code)
    assertTrue(notReady.timedOut)
  }

  @Test
  fun probeDoesNotMarkRefusedConnectionAsTimeout() {
    val closedPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
    val result = runBlocking {
      HealthProbe(connectTimeoutMs = 1000, readTimeoutMs = 200).probe(closedPort)
    }
    val notReady = result as HealthResult.NotReady
    assertNull(notReady.code)
    assertFalse(notReady.timedOut)
  }

  @Test
  fun probeReportsNotReadyForIncompleteOpenCode() {
    val body = """{"status":"starting","openCodePort":4000,"openCodeRunning":false,"isOpenCodeReady":false,"openCodeSecureConnection":true}"""
    val result = probeAgainst(httpResponse("200 OK", body)) { port -> HealthProbe().probe(port) }
    val notReady = result as HealthResult.NotReady
    assertEquals(200, notReady.code)
    assertTrue(notReady.summary.contains("openCodeRunning=false"))
  }
  @Test
  fun parsesHealthySnapshot() {
    val snapshot = HealthProbe.parseHealth(
      """
      {
        "status": "ok",
        "openchamberVersion": "2.11.2",
        "openCodePort": 41234,
        "openCodeRunning": true,
        "isOpenCodeReady": true,
        "openCodeSecureConnection": true,
        "openCodeAuthSource": "user-env"
      }
      """.trimIndent(),
    )
    assertEquals("ok", snapshot?.status)
    assertEquals("2.11.2", snapshot?.openChamberVersion)
    assertEquals(41234, snapshot?.openCodePort)
    assertTrue(snapshot?.openCodeRunning == true)
    assertTrue(snapshot?.isOpenCodeReady == true)
    assertTrue(snapshot?.openCodeSecureConnection == true)
    assertEquals("user-env", snapshot?.openCodeAuthSource)
  }

  @Test
  fun defaultsMissingOptionalFields() {
    val snapshot = HealthProbe.parseHealth("""{"status":"ok"}""")
    assertEquals("ok", snapshot?.status)
    assertEquals("unknown", snapshot?.openChamberVersion)
    assertEquals(-1, snapshot?.openCodePort)
    assertFalse(snapshot?.openCodeRunning == true)
    assertFalse(snapshot?.isOpenCodeReady == true)
    assertFalse(snapshot?.openCodeSecureConnection == true)
    assertNull(snapshot?.openCodeAuthSource)
  }

  @Test
  fun handlesNullAuthSource() {
    val snapshot = HealthProbe.parseHealth("""{"status":"ok","openCodeAuthSource":null}""")
    assertNull(snapshot?.openCodeAuthSource)
  }

  @Test
  fun returnsNullForMalformedJson() {
    assertNull(HealthProbe.parseHealth("not json"))
    assertNull(HealthProbe.parseHealth(""))
  }
}
