package me.yoganata.pocketchamber.runtime

import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL

data class WebSessionCookie(val name: String, val value: String)

sealed interface WebAuthResult {
  data class Success(val cookie: WebSessionCookie) : WebAuthResult
  data class Failure(val message: String) : WebAuthResult
}

/**
 * Logs in to OpenChamber's loopback UI by POSTing the Keystore password to /auth/session.
 * The returned session cookie is installed into WebView's CookieManager before loading the UI,
 * so the password never appears in a URL.
 */
object WebSessionAuth {
  private const val CONNECT_TIMEOUT_MS = 5000
  private const val READ_TIMEOUT_MS = 5000
  private const val MAX_ERROR_CHARS = 200

  /**
   * Checks whether WebView's existing cookie header is still accepted by the local server.
   * This lets a preserved browser session survive activity recreation and deferred password resets.
   */
  fun isSessionValid(port: Int, cookieHeader: String): Boolean {
    if (port !in 1..65535) return false
    if (cookieHeader.isBlank()) return false
    if (cookieHeader.any { it == '\r' || it == '\n' || it.code < 32 || it.code == 127 }) return false
    val connection = try {
      URL("http://127.0.0.1:$port/auth/session").openConnection(Proxy.NO_PROXY) as HttpURLConnection
    } catch (e: IOException) {
      return false
    }
    connection.instanceFollowRedirects = false
    connection.useCaches = false
    connection.requestMethod = "GET"
    connection.connectTimeout = CONNECT_TIMEOUT_MS
    connection.readTimeout = READ_TIMEOUT_MS
    connection.setRequestProperty("Accept", "application/json")
    connection.setRequestProperty("Cookie", cookieHeader)
    connection.setRequestProperty("Connection", "close")
    return try {
      connection.responseCode == HttpURLConnection.HTTP_OK
    } catch (e: IOException) {
      false
    } finally {
      connection.disconnect()
    }
  }

  fun login(port: Int, password: String): WebAuthResult {
    require(port in 1..65535) { "Invalid server port $port" }
    val connection = try {
      URL("http://127.0.0.1:$port/auth/session").openConnection(Proxy.NO_PROXY) as HttpURLConnection
    } catch (e: IOException) {
      return WebAuthResult.Failure(e.message ?: e::class.java.simpleName)
    }
    connection.instanceFollowRedirects = false
    connection.useCaches = false
    connection.requestMethod = "POST"
    connection.connectTimeout = CONNECT_TIMEOUT_MS
    connection.readTimeout = READ_TIMEOUT_MS
    connection.doOutput = true
    connection.setRequestProperty("Content-Type", "application/json")
    connection.setRequestProperty("Accept", "application/json")
    connection.setRequestProperty("Connection", "close")
    return try {
      val body = """{"password":${jsonQuote(password)},"trustDevice":true}"""
      connection.outputStream.use { output -> output.write(body.toByteArray(Charsets.UTF_8)) }
      val code = connection.responseCode
      if (code != HttpURLConnection.HTTP_OK) {
        val error = readLimited(connection.errorStream, MAX_ERROR_CHARS)
        connection.disconnect()
        return WebAuthResult.Failure(
          when (code) {
            HttpURLConnection.HTTP_UNAUTHORIZED -> "The local server rejected the saved UI password (HTTP 401)."
            else -> "UI sign-in failed with HTTP $code${if (error.isBlank()) "" else ": $error"}"
          },
        )
      }
      val cookie = findSessionCookie(connection, port)
      connection.disconnect()
      if (cookie == null) {
        WebAuthResult.Failure("OpenChamber signed in but did not return a session cookie.")
      } else {
        WebAuthResult.Success(cookie)
      }
    } catch (e: IOException) {
      connection.disconnect()
      WebAuthResult.Failure(e.message ?: e::class.java.simpleName)
    }
  }

  internal fun findSessionCookie(connection: HttpURLConnection, port: Int): WebSessionCookie? {
    val headers = connection.headerFields ?: return null
    val expected = "oc_ui_session_$port"
    var fallback: WebSessionCookie? = null
    for ((name, values) in headers) {
      if (name == null || !name.equals("Set-Cookie", ignoreCase = true)) continue
      for (header in values) {
        val cookie = parseCookieHeader(header) ?: continue
        if (cookie.name == expected) return cookie
        if (cookie.name.startsWith("oc_ui_session") && fallback == null) fallback = cookie
      }
    }
    return fallback
  }

  /** Extracts an OpenChamber UI session cookie from a WebView Cookie header. */
  fun sessionCookieFor(port: Int, cookieHeader: String): WebSessionCookie? {
    if (port !in 1..65535) return null
    if (cookieHeader.isBlank()) return null
    if (cookieHeader.any { it == '\r' || it == '\n' || it.code < 32 || it.code == 127 }) return null
    val expected = "oc_ui_session_$port"
    var fallback: WebSessionCookie? = null
    for (part in cookieHeader.split(';')) {
      val pair = part.trim()
      val separator = pair.indexOf('=')
      if (separator <= 0) continue
      val name = pair.substring(0, separator).trim()
      val value = pair.substring(separator + 1).trim()
      if (!COOKIE_NAME.matches(name) || !isCookieValue(value)) continue
      if (name == expected) return WebSessionCookie(name = name, value = value)
      if (name.startsWith("oc_ui_session") && fallback == null) {
        fallback = WebSessionCookie(name = name, value = value)
      }
    }
    return fallback
  }

  internal fun parseCookieHeader(header: String): WebSessionCookie? {
    val pair = header.substringBefore(';').trim()
    val separator = pair.indexOf('=')
    if (separator <= 0) return null
    val name = pair.substring(0, separator).trim()
    val value = pair.substring(separator + 1).trim()
    if (!COOKIE_NAME.matches(name) || !isCookieValue(value)) return null
    return WebSessionCookie(name = name, value = value)
  }

  private fun isCookieValue(value: String): Boolean =
    value.isNotEmpty() && value.all { ch ->
      ch.code in 0x21..0x7E && ch != '"' && ch != ',' && ch != ';' && ch != '\\'
    }

  private val COOKIE_NAME = Regex("^[A-Za-z0-9!#$%&'*+.^_`|~-]+$")

  private fun readLimited(stream: java.io.InputStream?, limit: Int): String {
    if (stream == null) return ""
    return stream.use { input ->
      val buffer = ByteArray(512)
      val output = StringBuilder()
      while (output.length < limit) {
        val read = input.read(buffer)
        if (read < 0) break
        output.append(String(buffer, 0, read, Charsets.UTF_8))
      }
      output.toString().take(limit).trim()
    }
  }

  private fun jsonQuote(value: String): String {
    val out = StringBuilder("\"")
    for (ch in value) {
      when (ch) {
        '"' -> out.append("\\\"")
        '\\' -> out.append("\\\\")
        '\b' -> out.append("\\b")
        '\u000C' -> out.append("\\f")
        '\n' -> out.append("\\n")
        '\r' -> out.append("\\r")
        '\t' -> out.append("\\t")
        else -> if (ch < ' ') out.append("\\u%04x".format(ch.code)) else out.append(ch)
      }
    }
    return out.append('"').toString()
  }
}
