package me.yoganata.pocketchamber.runtime

import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetSocketAddress
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebSessionAuthTest {
  @Test
  fun parseCookieHeaderReadsNameAndValueOnly() {
    val cookie = WebSessionAuth.parseCookieHeader(" oc_ui_session_3000 = token.value ; Path=/; HttpOnly")
    assertEquals(WebSessionCookie("oc_ui_session_3000", "token.value"), cookie)
    assertNull(WebSessionAuth.parseCookieHeader("no-separator"))
    assertNull(WebSessionAuth.parseCookieHeader("empty="))
    assertNull(WebSessionAuth.parseCookieHeader("=value"))
    assertNull(WebSessionAuth.parseCookieHeader("bad name=value"))
    assertNull(WebSessionAuth.parseCookieHeader("name=bad value"))
    assertNull(WebSessionAuth.parseCookieHeader("name=bad\\value"))
    assertEquals(
      WebSessionCookie("oc_ui_session_3000", "a.b_c-d=="),
      WebSessionAuth.parseCookieHeader("oc_ui_session_3000=a.b_c-d=="),
    )
  }

  @Test
  fun loopbackAuthBypassesSystemHttpProxy() {
    val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
    val port = server.address.port
    server.createContext("/auth/session") { exchange ->
      val body = "{\"authenticated\":true}".toByteArray()
      when (exchange.requestMethod) {
        "GET" -> {
          val accepted = exchange.requestHeaders.getFirst("Cookie") == "oc_ui_session_$port=token"
          exchange.sendResponseHeaders(if (accepted) 200 else 401, body.size.toLong())
          exchange.responseBody.use { it.write(body) }
        }
        "POST" -> {
          exchange.requestBody.readBytes()
          exchange.responseHeaders.add("Set-Cookie", "oc_ui_session_$port=token; Path=/; HttpOnly")
          exchange.sendResponseHeaders(200, body.size.toLong())
          exchange.responseBody.use { it.write(body) }
        }
        else -> exchange.sendResponseHeaders(405, -1)
      }
    }
    server.start()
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
      val result = WebSessionAuth.login(port, "secret")
      assertTrue(result is WebAuthResult.Success)
      assertTrue(WebSessionAuth.isSessionValid(port, "oc_ui_session_$port=token"))
    } finally {
      ProxySelector.setDefault(previous)
      server.stop(0)
    }
  }

  @Test
  fun loginPrefersCookieNamedForTheCurrentPort() {
    val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
    val port = server.address.port
    server.createContext("/auth/session") { exchange ->
      exchange.responseHeaders.add("Set-Cookie", "oc_ui_session_other=stale; Path=/")
      exchange.responseHeaders.add("Set-Cookie", "oc_ui_session_$port=fresh; Path=/; HttpOnly")
      val body = "{\"authenticated\":true}".toByteArray()
      exchange.sendResponseHeaders(200, body.size.toLong())
      exchange.responseBody.use { it.write(body) }
    }
    server.start()
    try {
      val result = WebSessionAuth.login(port, "secret")
      assertTrue(result is WebAuthResult.Success)
      val cookie = (result as WebAuthResult.Success).cookie
      assertEquals("oc_ui_session_$port", cookie.name)
      assertEquals("fresh", cookie.value)
    } finally {
      server.stop(0)
    }
  }

  @Test
  fun loginPostsPasswordAndExtractsPortScopedCookie() {
    val receivedMethod = AtomicReference<String>()
    val receivedBody = AtomicReference<String>()
    val receivedContentType = AtomicReference<String>()
    val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
    val port = server.address.port
    server.createContext("/auth/session") { exchange ->
      receivedMethod.set(exchange.requestMethod)
      receivedContentType.set(exchange.requestHeaders.getFirst("Content-Type"))
      receivedBody.set(exchange.requestBody.readBytes().toString(Charsets.UTF_8))
      exchange.responseHeaders.add(
        "Set-Cookie",
        "oc_ui_session_$port=token-value; Path=/; HttpOnly; SameSite=Strict",
      )
      val body = "{\"authenticated\":true}".toByteArray()
      exchange.sendResponseHeaders(200, body.size.toLong())
      exchange.responseBody.use { it.write(body) }
    }
    server.start()
    try {
      val result = WebSessionAuth.login(port, "s3cret\"\\value")
      assertTrue(result is WebAuthResult.Success)
      val cookie = (result as WebAuthResult.Success).cookie
      assertEquals("oc_ui_session_$port", cookie.name)
      assertEquals("token-value", cookie.value)
      assertEquals("POST", receivedMethod.get())
      assertTrue(receivedContentType.get().orEmpty().startsWith("application/json"))
      assertEquals(
        "{\"password\":\"s3cret\\\"\\\\value\",\"trustDevice\":true}",
        receivedBody.get(),
      )
    } finally {
      server.stop(0)
    }
  }

  @Test
  fun loginReportsMissingCookieAndRejectedPassword() {
    val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
    server.createContext("/auth/session") { exchange ->
      val body = "{\"error\":\"Invalid credentials\"}".toByteArray()
      exchange.sendResponseHeaders(401, body.size.toLong())
      exchange.responseBody.use { it.write(body) }
    }
    server.start()
    try {
      val result = WebSessionAuth.login(server.address.port, "wrong")
      assertTrue(result is WebAuthResult.Failure)
      val message = (result as WebAuthResult.Failure).message
      assertTrue(message.contains("401"))
    } finally {
      server.stop(0)
    }

    val cookieLess = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
    cookieLess.createContext("/auth/session") { exchange ->
      val body = "{\"authenticated\":true}".toByteArray()
      exchange.sendResponseHeaders(200, body.size.toLong())
      exchange.responseBody.use { it.write(body) }
    }
    cookieLess.start()
    try {
      val result = WebSessionAuth.login(cookieLess.address.port, "right")
      assertTrue(result is WebAuthResult.Failure)
      assertTrue((result as WebAuthResult.Failure).message.contains("session cookie"))
    } finally {
      cookieLess.stop(0)
    }
  }

  @Test
  fun existingCookieValidityIsCheckedWithSessionStatus() {
    val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
    val port = server.address.port
    server.createContext("/auth/session") { exchange ->
      val accepted = exchange.requestMethod == "GET" &&
        exchange.requestHeaders.getFirst("Cookie") == "oc_ui_session_$port=valid-token"
      val code = if (accepted) 200 else 401
      val body = (if (accepted) "{\"authenticated\":true}" else "{\"authenticated\":false}").toByteArray()
      exchange.sendResponseHeaders(code, body.size.toLong())
      exchange.responseBody.use { it.write(body) }
    }
    server.start()
    try {
      assertTrue(WebSessionAuth.isSessionValid(port, "oc_ui_session_$port=valid-token"))
      assertFalse(WebSessionAuth.isSessionValid(port, "oc_ui_session_$port=expired"))
      assertFalse(WebSessionAuth.isSessionValid(port, ""))
      assertFalse(WebSessionAuth.isSessionValid(port, "oc_ui_session_$port=expired\nX-Test: 1"))
      assertFalse(WebSessionAuth.isSessionValid(port, "oc_ui_session_$port=expired\rX-Test: 1"))
      assertFalse(WebSessionAuth.isSessionValid(0, "oc_ui_session_$port=valid-token"))
      assertFalse(WebSessionAuth.isSessionValid(70000, "oc_ui_session_$port=valid-token"))
    } finally {
      server.stop(0)
    }
  }
}
