package me.yoganata.pocketchamber.web

import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import me.yoganata.pocketchamber.runtime.LocalWebSessionStore
import me.yoganata.pocketchamber.runtime.OpenChamberCatalogStatus
import me.yoganata.pocketchamber.runtime.OpenChamberUpdateCenter
import me.yoganata.pocketchamber.runtime.OpenChamberUpdateClient
import me.yoganata.pocketchamber.runtime.OpenChamberVersionOperationStatus
import me.yoganata.pocketchamber.runtime.SemanticVersion
import me.yoganata.pocketchamber.runtime.WebSessionAuth
import org.json.JSONObject

data class LocalWebResponse(
  val statusCode: Int,
  val body: String,
  val contentType: String = "application/json",
)

/**
 * Implements the two OpenChamber web updater endpoints that Pocket Chamber owns in the local
 * WebView. Requests stay on the loopback origin, require the current UI session cookie, and
 * installations only start from a same-origin authenticated POST.
 */
class OpenChamberWebUpdateEndpoint(
  val port: Int,
  private val sessionStore: LocalWebSessionStore,
  private val updateCenter: OpenChamberUpdateCenter,
  private val updateClient: OpenChamberUpdateClient,
  private val operationStatus: () -> OpenChamberVersionOperationStatus,
  private val startInstall: (String) -> Unit,
  private val serverReady: () -> Boolean = { true },
) {
  private val localOrigin = "http://127.0.0.1:$port"

  fun matches(url: String): Boolean = parseEndpoint(url) != null

  suspend fun handle(
    method: String,
    url: String,
    headers: Map<String, String>,
    cookieFallback: String?,
  ): LocalWebResponse? {
    val uri = parseEndpoint(url) ?: return null
    val check = uri.rawPath == UPDATE_CHECK_PATH
    if (!originAllowed(headers)) {
      return errorResponse(403, "Cross-origin update requests are not allowed.", "FORBIDDEN", null)
    }
    if (!authorized(headers, cookieFallback)) {
      return errorResponse(401, "A valid local OpenChamber session is required.", "UNAUTHORIZED", null)
    }
    return if (check) {
      if (!method.equals("GET", ignoreCase = true)) {
        errorResponse(405, "Use GET for update-check.", "METHOD_NOT_ALLOWED", null)
      } else {
        handleCheck(updateStatus = queryParam(uri, "updateStatus") == "true")
      }
    } else {
      if (!method.equals("POST", ignoreCase = true)) {
        errorResponse(405, "Use POST for update-install.", "METHOD_NOT_ALLOWED", null)
      } else {
        handleInstall()
      }
    }
  }

  fun unexpectedFailure(message: String): LocalWebResponse =
    errorResponse(500, message, "UPDATE_BRIDGE_FAILED", null)

  private suspend fun handleCheck(updateStatus: Boolean): LocalWebResponse {
    val operation = operationStatus()
    if (updateStatus) {
      if (operation.running) {
        val current = operation.currentVersion ?: operation.fromVersion ?: safeInstalledVersion()
        if (current == null) {
          return errorResponse(503, "OpenChamber is not installed yet.", "UPDATE_STATUS_UNAVAILABLE", null)
        }
        val payload = JSONObject().apply {
          put("available", true)
          put("currentVersion", current)
          operation.targetVersion?.let { put("version", it) }
        }
        return jsonResponse(200, payload)
      }
      if (operation.failed) {
        val current = operation.currentVersion ?: safeInstalledVersion()
        return errorResponse(
          503,
          operation.error?.takeIf { it.isNotBlank() } ?: "OpenChamber update failed.",
          failureCode(operation),
          current,
        )
      }
      val current = operation.currentVersion ?: safeInstalledVersion()
        ?: return errorResponse(503, "OpenChamber is not installed yet.", "UPDATE_STATUS_UNAVAILABLE", null)
      return availabilityResponse(current, updateCenter.cachedStatus())
    }
    val actual = safeInstalledVersion()
    if (operation.running) {
      return errorResponse(
        409,
        "An OpenChamber version operation is already running.",
        "UPDATE_IN_PROGRESS",
        operation.currentVersion ?: actual,
      )
    }
    val status = fetchStatus() ?: return statusFailure(actual)
    val installed = actual ?: status.installedVersion
      ?: return errorResponse(503, "OpenChamber is not installed yet.", "UPDATE_CHECK_FAILED", null)
    val installedVersion = SemanticVersion.parse(installed)
      ?: return errorResponse(
        503,
        "Unable to read the installed OpenChamber version '$installed'.",
        "UPDATE_CHECK_FAILED",
        installed,
      )
    val latest = status.entries.firstOrNull()
      ?: return errorResponse(
        503,
        "The signed OpenChamber catalog has no stable versions.",
        "UPDATE_CHECK_FAILED",
        installed,
      )
    if (latest.semanticVersion <= installedVersion) {
      return jsonResponse(
        200,
        JSONObject().apply {
          put("available", false)
          put("currentVersion", installed)
        },
      )
    }
    return availableResponse(installed, latest, status.compatibilityProblem(latest) != null)
  }

  private suspend fun handleInstall(): LocalWebResponse {
    val operation = operationStatus()
    if (operation.running) {
      return errorResponse(
        409,
        "An OpenChamber version operation is already running.",
        "UPDATE_IN_PROGRESS",
        operation.currentVersion ?: safeInstalledVersion(),
      )
    }
    val actual = safeInstalledVersion()
    if (!serverReady()) {
      return errorResponse(
        503,
        "OpenChamber is not running; wait until it is ready before updating.",
        "UPDATE_NOT_READY",
        actual,
      )
    }
    val status = fetchStatus() ?: return statusFailure(actual)
    val installed = actual ?: status.installedVersion
      ?: return errorResponse(503, "OpenChamber is not installed yet.", "UPDATE_INSTALL_FAILED", null)
    val installedVersion = SemanticVersion.parse(installed)
      ?: return errorResponse(
        503,
        "Unable to read the installed OpenChamber version '$installed'.",
        "UPDATE_INSTALL_FAILED",
        installed,
      )
    val latest = status.entries.firstOrNull()
      ?: return errorResponse(
        503,
        "The signed OpenChamber catalog has no stable versions.",
        "UPDATE_INSTALL_FAILED",
        installed,
      )
    if (latest.semanticVersion <= installedVersion) {
      return errorResponse(
        409,
        "OpenChamber $installed is already up to date.",
        "UPDATE_NOT_AVAILABLE",
        installed,
      )
    }
    status.compatibilityProblem(latest)?.let { problem ->
      return errorResponse(409, problem, "UPDATE_INCOMPATIBLE", installed)
    }
    if (operationStatus().running) {
      return errorResponse(
        409,
        "An OpenChamber version operation is already running.",
        "UPDATE_IN_PROGRESS",
        installed,
      )
    }
    if (!serverReady()) {
      return errorResponse(
        503,
        "OpenChamber is not running; wait until it is ready before updating.",
        "UPDATE_NOT_READY",
        installed,
      )
    }
    try {
      startInstall(latest.version)
    } catch (e: Exception) {
      return errorResponse(
        503,
        "Unable to start the OpenChamber ${latest.version} update: ${e.message ?: e::class.java.simpleName}",
        "UPDATE_INSTALL_FAILED",
        installed,
      )
    }
    return jsonResponse(
      200,
      JSONObject().apply {
        put("success", true)
        put("autoRestart", true)
        put("updateOwner", "pocket-chamber")
        put("version", latest.version)
      },
    )
  }

  private fun availabilityResponse(current: String, status: OpenChamberCatalogStatus?): LocalWebResponse {
    val installedVersion = SemanticVersion.parse(current)
    val latest = status?.entries?.firstOrNull()
    if (status != null && installedVersion != null && latest != null && latest.semanticVersion > installedVersion) {
      return availableResponse(current, latest, status.compatibilityProblem(latest) != null)
    }
    return jsonResponse(
      200,
      JSONObject().apply {
        put("available", false)
        put("currentVersion", current)
      },
    )
  }

  private fun availableResponse(
    installed: String,
    entry: me.yoganata.pocketchamber.runtime.OpenChamberCatalogEntry,
    blocked: Boolean,
  ): LocalWebResponse =
    jsonResponse(
      200,
      JSONObject().apply {
        put("available", true)
        put("version", entry.version)
        put("currentVersion", installed)
        put("body", entry.changelog)
        put("releaseUrl", entry.releaseUrl)
        put("packageManager", "npm")
        put("installBlocked", blocked)
      },
    )

  private suspend fun fetchStatus(): OpenChamberCatalogStatus? =
    try {
      withTimeoutOrNull(CATALOG_TIMEOUT_MS) { updateCenter.status() }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      null
    }

  private fun statusFailure(actual: String?): LocalWebResponse =
    errorResponse(
      503,
      "Unable to verify the signed OpenChamber version catalog right now.",
      "UPDATE_CHECK_FAILED",
      actual,
    )

  private fun safeInstalledVersion(): String? =
    try {
      updateClient.installedVersion()
    } catch (_: Exception) {
      null
    }

  private fun failureCode(operation: OpenChamberVersionOperationStatus): String =
    when (operation.operation) {
      "switch", "rollback" -> "UPDATE_RESTART_FAILED"
      else -> "UPDATE_INSTALL_FAILED"
    }

  private fun parseEndpoint(url: String): URI? {
    val uri = try {
      URI(url)
    } catch (_: Exception) {
      return null
    }
    if (!uri.scheme.equals("http", ignoreCase = true)) return null
    if (!uri.host.equals("127.0.0.1", ignoreCase = true)) return null
    if (uri.port != port) return null
    if (uri.userInfo != null) return null
    return when (uri.rawPath) {
      UPDATE_CHECK_PATH, UPDATE_INSTALL_PATH -> uri
      else -> null
    }
  }

  private fun originAllowed(headers: Map<String, String>): Boolean {
    header(headers, "Origin")?.let { origin ->
      if (!origin.equals(localOrigin, ignoreCase = true)) return false
    }
    header(headers, "Referer")?.let { referer ->
      val uri = try {
        URI(referer)
      } catch (_: Exception) {
        return false
      }
      if (!uri.scheme.equals("http", ignoreCase = true)) return false
      if (!uri.host.equals("127.0.0.1", ignoreCase = true)) return false
      if (uri.port != port) return false
      if (uri.userInfo != null) return false
    }
    header(headers, "Sec-Fetch-Site")?.let { site ->
      if (!site.equals("same-origin", ignoreCase = true) && !site.equals("none", ignoreCase = true)) {
        return false
      }
    }
    return true
  }

  private fun authorized(headers: Map<String, String>, cookieFallback: String?): Boolean {
    val explicit = header(headers, "Cookie")
    val cookieHeader = if (!explicit.isNullOrBlank()) explicit else cookieFallback
    if (cookieHeader.isNullOrBlank()) return false
    val requestCookie = WebSessionAuth.sessionCookieFor(port, cookieHeader) ?: return false
    val expected = sessionStore.cookieFor(port) ?: return false
    if (requestCookie.name != expected.name) return false
    return MessageDigest.isEqual(
      requestCookie.value.toByteArray(Charsets.UTF_8),
      expected.value.toByteArray(Charsets.UTF_8),
    )
  }

  private fun queryParam(uri: URI, name: String): String? {
    val query = uri.rawQuery ?: return null
    for (part in query.split('&')) {
      if (part.isEmpty()) continue
      val separator = part.indexOf('=')
      val rawName = if (separator >= 0) part.substring(0, separator) else part
      val rawValue = if (separator >= 0) part.substring(separator + 1) else ""
      val key = decode(rawName) ?: continue
      if (key != name) continue
      return decode(rawValue)
    }
    return null
  }

  private fun decode(value: String): String? =
    try {
      URLDecoder.decode(value, "UTF-8")
    } catch (_: IllegalArgumentException) {
      null
    }

  private fun header(headers: Map<String, String>, name: String): String? {
    for ((key, value) in headers) {
      if (key.equals(name, ignoreCase = true)) return value
    }
    return null
  }

  private fun jsonResponse(statusCode: Int, payload: JSONObject): LocalWebResponse =
    LocalWebResponse(statusCode = statusCode, body = payload.toString())

  private fun errorResponse(
    statusCode: Int,
    message: String,
    code: String?,
    currentVersion: String?,
  ): LocalWebResponse =
    jsonResponse(
      statusCode,
      JSONObject().apply {
        put("error", message.ifBlank { "OpenChamber update request failed." })
        code?.let { put("code", it) }
        currentVersion?.let { put("currentVersion", it) }
      },
    )

  companion object {
    const val UPDATE_CHECK_PATH = "/api/openchamber/update-check"
    const val UPDATE_INSTALL_PATH = "/api/openchamber/update-install"
    private const val CATALOG_TIMEOUT_MS = 20_000L
  }
}

class OpenChamberWebUpdateInterceptor(
  private val endpoint: OpenChamberWebUpdateEndpoint,
  private val cookieForUrl: (String) -> String? = { url ->
    try {
      CookieManager.getInstance().getCookie(url)
    } catch (_: Exception) {
      null
    }
  },
) {
  fun intercept(request: WebResourceRequest): WebResourceResponse? {
    val url = request.url?.toString() ?: return null
    if (!endpoint.matches(url)) return null
    val headers = try {
      request.requestHeaders ?: emptyMap()
    } catch (_: Exception) {
      emptyMap()
    }
    val cookieFallback = try {
      cookieForUrl("http://127.0.0.1:${endpoint.port}/")
    } catch (_: Exception) {
      null
    }
    val response = try {
      runBlocking {
        endpoint.handle(
          method = request.method.orEmpty(),
          url = url,
          headers = headers,
          cookieFallback = cookieFallback,
        )
      }
    } catch (error: Exception) {
      endpoint.unexpectedFailure(
        "Unable to handle the OpenChamber update request: ${error.message ?: error::class.java.simpleName}",
      )
    } ?: return null
    return response.toWebResourceResponse()
  }

  private fun LocalWebResponse.toWebResourceResponse(): WebResourceResponse {
    val responseHeaders = mapOf(
      "Cache-Control" to "no-store",
      "X-Content-Type-Options" to "nosniff",
    )
    return WebResourceResponse(
      contentType,
      "utf-8",
      statusCode,
      reasonPhrase(statusCode),
      responseHeaders,
      ByteArrayInputStream(body.toByteArray(Charsets.UTF_8)),
    )
  }

  private fun reasonPhrase(statusCode: Int): String =
    when (statusCode) {
      200 -> "OK"
      401 -> "Unauthorized"
      403 -> "Forbidden"
      405 -> "Method Not Allowed"
      409 -> "Conflict"
      500 -> "Internal Server Error"
      503 -> "Service Unavailable"
      else -> "Error"
    }
}
