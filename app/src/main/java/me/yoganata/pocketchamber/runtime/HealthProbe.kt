package me.yoganata.pocketchamber.runtime

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

data class HealthSnapshot(
  val status: String,
  val openChamberVersion: String,
  val openCodePort: Int,
  val openCodeRunning: Boolean,
  val isOpenCodeReady: Boolean,
  val openCodeSecureConnection: Boolean,
  val openCodeAuthSource: String?,
)

sealed interface HealthResult {
  data class Healthy(val snapshot: HealthSnapshot) : HealthResult
  data class NotReady(val code: Int?, val summary: String, val timedOut: Boolean = false) : HealthResult
  data class Insecure(val summary: String) : HealthResult
}

class HealthProbe(
  private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
  private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
  private val maxBodyBytes: Int = DEFAULT_MAX_BODY_BYTES,
) {
  init {
    require(maxBodyBytes > 0) { "maxBodyBytes must be positive" }
  }

  suspend fun probe(port: Int): HealthResult =
    withContext(Dispatchers.IO) {
      val connection =
        URL("http://127.0.0.1:$port/health").openConnection(Proxy.NO_PROXY) as HttpURLConnection
      connection.instanceFollowRedirects = false
      connection.useCaches = false
      connection.requestMethod = "GET"
      connection.connectTimeout = connectTimeoutMs
      connection.readTimeout = readTimeoutMs
      connection.setRequestProperty("Accept", "application/json")
      connection.setRequestProperty("Connection", "close")
      try {
        val code = connection.responseCode
        if (code !in 200..299) {
          val body = readBody(connection, code, ERROR_BODY_LIMIT_BYTES).orEmpty()
          HealthResult.NotReady(code, "HTTP $code${if (body.isBlank()) "" else ": ${body.take(200)}"}")
        } else {
          val body = readBody(connection, code, maxBodyBytes)
          if (body == null) {
            HealthResult.NotReady(code, "Response body exceeded $maxBodyBytes bytes")
          } else {
            val snapshot = parseHealth(body)
            if (snapshot == null) {
              HealthResult.NotReady(code, "Invalid /health JSON")
            } else {
              when {
                !snapshot.openCodeRunning || !snapshot.isOpenCodeReady ->
                  HealthResult.NotReady(
                    code,
                    "openCodeRunning=${snapshot.openCodeRunning} isOpenCodeReady=${snapshot.isOpenCodeReady}",
                  )
                !snapshot.openCodeSecureConnection ->
                  HealthResult.Insecure("OpenCode reported openCodeSecureConnection=false")
                snapshot.openCodePort !in 1..65535 ->
                  HealthResult.NotReady(code, "Invalid openCodePort=${snapshot.openCodePort}")
                snapshot.status != "ok" ->
                  HealthResult.NotReady(code, "status=${snapshot.status}")
                else -> HealthResult.Healthy(snapshot)
              }
            }
          }
        }
      } catch (e: SocketTimeoutException) {
        HealthResult.NotReady(null, e.message ?: "timeout", timedOut = true)
      } catch (e: IOException) {
        HealthResult.NotReady(null, e.message ?: e::class.java.simpleName)
      } finally {
        connection.disconnect()
      }
    }

  /** Returns up to [limitBytes] of the response body, or null when the body is larger. */
  private fun readBody(connection: HttpURLConnection, code: Int, limitBytes: Int): String? {
    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
    if (stream == null) return ""
    return readLimited(stream, limitBytes)
  }

  private fun readLimited(stream: InputStream, limitBytes: Int): String? {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(READ_BUFFER_BYTES)
    stream.use { input ->
      while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        if (read == 0) continue
        val remaining = limitBytes - output.size()
        if (remaining <= 0) return null
        if (read > remaining) {
          output.write(buffer, 0, remaining)
          return null
        }
        output.write(buffer, 0, read)
        if (output.size() == limitBytes) {
          if (input.read() >= 0) return null
          break
        }
      }
    }
    return output.toString(Charsets.UTF_8.name())
  }

  companion object {
    private const val DEFAULT_CONNECT_TIMEOUT_MS = 2_500
    private const val DEFAULT_READ_TIMEOUT_MS = 15_000
    private const val DEFAULT_MAX_BODY_BYTES = 64 * 1024
    private const val ERROR_BODY_LIMIT_BYTES = 512
    private const val READ_BUFFER_BYTES = 4096

    internal fun parseHealth(body: String): HealthSnapshot? {
      val json = try {
        JSONObject(body)
      } catch (e: JSONException) {
        return null
      }
      val status = json.optString("status", "")
      return HealthSnapshot(
        status = status,
        openChamberVersion = json.optString("openchamberVersion", "unknown"),
        openCodePort = json.optInt("openCodePort", -1),
        openCodeRunning = json.optBoolean("openCodeRunning", false),
        isOpenCodeReady = json.optBoolean("isOpenCodeReady", false),
        openCodeSecureConnection = json.optBoolean("openCodeSecureConnection", false),
        openCodeAuthSource = if (json.isNull("openCodeAuthSource")) {
          null
        } else {
          json.optString("openCodeAuthSource").takeIf { it.isNotEmpty() }
        },
      )
    }
  }
}
