package me.yoganata.pocketchamber.web

import android.net.Uri
import android.webkit.WebResourceRequest
import java.io.File
import kotlinx.coroutines.runBlocking
import me.yoganata.pocketchamber.runtime.LocalWebSessionStore
import me.yoganata.pocketchamber.runtime.OpenChamberCatalogEntry
import me.yoganata.pocketchamber.runtime.OpenChamberUpdateCenter
import me.yoganata.pocketchamber.runtime.OpenChamberUpdateClient
import me.yoganata.pocketchamber.runtime.OpenChamberUpdateTestSupport
import me.yoganata.pocketchamber.runtime.OpenChamberVersionOperationStatus
import me.yoganata.pocketchamber.runtime.RuntimeFailure
import me.yoganata.pocketchamber.runtime.RuntimeLayout
import me.yoganata.pocketchamber.runtime.WebSessionCookie
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OpenChamberWebUpdateEndpointTest {
  @get:Rule
  val temp = TemporaryFolder()

  private val port = 3100
  private val keys = OpenChamberUpdateTestSupport.generateKeyPair()
  private val publicKeyPem = OpenChamberUpdateTestSupport.publicKeyPem(keys.public)
  private val cookie = WebSessionCookie("oc_ui_session_$port", "session-secret")
  private val cookieHeader = "${cookie.name}=${cookie.value}"
  private val origin = "http://127.0.0.1:$port"
  private lateinit var layout: RuntimeLayout
  private lateinit var sessionStore: LocalWebSessionStore

  private class OperationHolder(var value: OpenChamberVersionOperationStatus = OpenChamberVersionOperationStatus())

  private data class Harness(
    val endpoint: OpenChamberWebUpdateEndpoint,
    val operations: OperationHolder,
    val starts: MutableList<String>,
  )

  private class FakeWebRequest(
    private val url: String,
    private val method: String = "GET",
    private val headers: Map<String, String> = emptyMap(),
  ) : WebResourceRequest {
    override fun getUrl(): Uri = Uri.parse(url)
    override fun isForMainFrame(): Boolean = false
    override fun isRedirect(): Boolean = false
    override fun hasGesture(): Boolean = false
    override fun getMethod(): String = method
    override fun getRequestHeaders(): MutableMap<String, String> = headers.toMutableMap()
  }

  @Before
  fun setUp() {
    val filesRoot = File(temp.root, "files").apply { assertTrue(mkdirs() || isDirectory) }
    layout = RuntimeLayout(filesRoot)
    layout.ensureBaseDirectories()
    sessionStore = LocalWebSessionStore().apply { set(port, cookie) }
  }

  private fun createHarness(
    vararg entries: OpenChamberCatalogEntry,
    installed: String = "2.11.2",
    node: String = "24.24.0",
    failCatalog: Boolean = false,
    readyAtStart: Boolean = true,
    startFailure: Exception? = null,
  ): Harness {
    OpenChamberUpdateTestSupport.writeOpenChamberTree(layout.appDir, installed)
    val payload = OpenChamberUpdateTestSupport.catalogPayload(
      *entries.map { entry ->
        OpenChamberUpdateTestSupport.entryJson(
          version = entry.version,
          minNodeVersion = entry.minNodeVersion,
          url = entry.artifact.url,
          sha256 = entry.artifact.sha256,
          sizeBytes = entry.artifact.sizeBytes,
          packageJson = entry.packageJson,
          changelog = entry.changelog,
          releaseUrl = entry.releaseUrl,
        )
      }.toTypedArray(),
    )
    val client = OpenChamberUpdateClient(
      layout = layout,
      manifestUrl = "https://example.com/openchamber-update.json",
      publicKeyPem = publicKeyPem,
      nodeVersion = { me.yoganata.pocketchamber.runtime.SemanticVersion.parse(node) },
      manifestFetcher = { _, _ ->
        if (failCatalog) throw RuntimeFailure("download", "catalog offline")
        OpenChamberUpdateTestSupport.envelope(payload, keys.private)
      },
    )
    val center = OpenChamberUpdateCenter(client)
    val operations = OperationHolder()
    val starts = mutableListOf<String>()
    val endpoint = OpenChamberWebUpdateEndpoint(
      port = port,
      sessionStore = sessionStore,
      updateCenter = center,
      updateClient = client,
      operationStatus = { operations.value },
      startInstall = { version ->
        if (startFailure != null) throw startFailure
        starts.add(version)
      },
      serverReady = { readyAtStart },
    )
    return Harness(endpoint, operations, starts)
  }

  private fun Harness.get(
    url: String = "$origin/api/openchamber/update-check?appType=web&reportUsage=false",
    headers: Map<String, String> = mapOf("Cookie" to cookieHeader),
    cookieFallback: String? = null,
  ): LocalWebResponse? = runBlocking {
    endpoint.handle("GET", url, headers, cookieFallback)
  }

  private fun Harness.post(
    url: String = "$origin/api/openchamber/update-install",
    headers: Map<String, String> = mapOf("Cookie" to cookieHeader, "Origin" to origin),
  ): LocalWebResponse? = runBlocking {
    endpoint.handle("POST", url, headers, null)
  }

  private fun LocalWebResponse?.json(): JSONObject {
    assertNotNull(this)
    return JSONObject(this!!.body)
  }

  @Test
  fun interceptsOnlyLocalEndpointUrls() {
    val harness = createHarness(OpenChamberUpdateTestSupport.entry("2.12.0"))
    assertFalse(harness.endpoint.matches("https://example.com/api/openchamber/update-check"))
    assertFalse(harness.endpoint.matches("http://127.0.0.1:3101/api/openchamber/update-check"))
    assertFalse(harness.endpoint.matches("$origin/api/openchamber/release-notes"))
    assertFalse(harness.endpoint.matches("$origin/api/openchamber/update-check/"))
    assertTrue(harness.endpoint.matches("$origin/api/openchamber/update-check"))
    assertTrue(harness.endpoint.matches("$origin/api/openchamber/update-install"))
    assertNull(harness.get(url = "$origin/api/openchamber/release-notes"))
    assertNull(harness.get(url = "https://example.com/api/openchamber/update-check"))
  }

  @Test
  fun enforcesOriginMethodAndSessionGuards() {
    val harness = createHarness(OpenChamberUpdateTestSupport.entry("2.12.0"))
    val noSession = harness.get(headers = emptyMap())
    assertEquals(401, noSession!!.statusCode)
    assertTrue(noSession.json().getString("error").isNotBlank())

    val wrongCookie = harness.get(headers = mapOf("Cookie" to "oc_ui_session_$port=wrong"))
    assertEquals(401, wrongCookie!!.statusCode)
    assertEquals(401, harness.get(headers = emptyMap(), cookieFallback = "$port=other")!!.statusCode)

    val crossOrigin = harness.get(
      headers = mapOf("Cookie" to cookieHeader, "Origin" to "http://127.0.0.1:9999"),
    )
    assertEquals(403, crossOrigin!!.statusCode)
    val badReferer = harness.get(
      headers = mapOf("Cookie" to cookieHeader, "Referer" to "https://example.com/page"),
    )
    assertEquals(403, badReferer!!.statusCode)
    val crossSite = harness.get(
      headers = mapOf("Cookie" to cookieHeader, "Sec-Fetch-Site" to "cross-site"),
    )
    assertEquals(403, crossSite!!.statusCode)
    val sameOrigin = harness.get(
      headers = mapOf("Cookie" to cookieHeader, "Origin" to origin, "Referer" to "$origin/settings", "Sec-Fetch-Site" to "same-origin"),
    )
    assertEquals(200, sameOrigin!!.statusCode)

    val fallback = harness.get(headers = emptyMap(), cookieFallback = "other=1; $cookieHeader; more=2")
    assertEquals(200, fallback!!.statusCode)
    assertEquals(401, harness.get(headers = mapOf("Cookie" to "oc_ui_session_$port=wrong"), cookieFallback = cookieHeader)!!.statusCode)

    val postCheck = runBlocking {
      harness.endpoint.handle("POST", "$origin/api/openchamber/update-check", mapOf("Cookie" to cookieHeader), null)
    }
    assertEquals(405, postCheck!!.statusCode)
    val getInstall = harness.get(url = "$origin/api/openchamber/update-install")
    assertEquals(405, getInstall!!.statusCode)
    assertTrue(harness.starts.isEmpty())
  }

  @Test
  fun updateCheckReturnsSignedCatalogUpdateAndCompatibility() {
    val entry = OpenChamberUpdateTestSupport.entry("2.12.0", changelog = "Release notes 2.12.0")
    val harness = createHarness(entry)
    val available = harness.get()!!
    assertEquals(200, available.statusCode)
    val json = available.json()
    assertTrue(json.getBoolean("available"))
    assertEquals("2.12.0", json.getString("version"))
    assertEquals("2.11.2", json.getString("currentVersion"))
    assertEquals("Release notes 2.12.0", json.getString("body"))
    assertEquals(entry.releaseUrl, json.getString("releaseUrl"))
    assertEquals("npm", json.getString("packageManager"))
    assertFalse(json.getBoolean("installBlocked"))

    val blocked = createHarness(OpenChamberUpdateTestSupport.entry("2.12.0", minNodeVersion = "25.0.0")).get()!!
    assertEquals(200, blocked.statusCode)
    assertTrue(blocked.json().getBoolean("available"))
    assertTrue(blocked.json().getBoolean("installBlocked"))

    val upToDate = createHarness(OpenChamberUpdateTestSupport.entry("2.12.0"), installed = "2.12.0").get()!!
    assertEquals(200, upToDate.statusCode)
    assertFalse(upToDate.json().getBoolean("available"))
    assertEquals("2.12.0", upToDate.json().getString("currentVersion"))
  }

  @Test
  fun updateCheckFailureReturnsJsonErrorWithoutStartingInstall() {
    val harness = createHarness(OpenChamberUpdateTestSupport.entry("2.12.0"), failCatalog = true)
    val failure = harness.get()!!
    assertEquals(503, failure.statusCode)
    val json = failure.json()
    assertTrue(json.getString("error").isNotBlank())
    assertEquals("UPDATE_CHECK_FAILED", json.getString("code"))
    assertEquals("2.11.2", json.getString("currentVersion"))
    assertTrue(harness.starts.isEmpty())
  }

  @Test
  fun updateInstallStartsHostPipelineOnlyOnAuthenticatedPost() {
    val harness = createHarness(OpenChamberUpdateTestSupport.entry("2.12.0"))
    val ok = harness.post()!!
    assertEquals(200, ok.statusCode)
    val json = ok.json()
    assertTrue(json.getBoolean("success"))
    assertTrue(json.getBoolean("autoRestart"))
    assertEquals("pocket-chamber", json.getString("updateOwner"))
    assertEquals("2.12.0", json.getString("version"))
    assertEquals(listOf("2.12.0"), harness.starts)

    val incompatible = createHarness(OpenChamberUpdateTestSupport.entry("2.12.0", minNodeVersion = "25.0.0"))
    val incompatibleResult = incompatible.post()!!
    assertEquals(409, incompatibleResult.statusCode)
    assertEquals("UPDATE_INCOMPATIBLE", incompatibleResult.json().getString("code"))
    assertTrue(incompatibleResult.json().getString("error").contains("Node.js"))
    assertTrue(incompatible.starts.isEmpty())

    val upToDate = createHarness(OpenChamberUpdateTestSupport.entry("2.12.0"), installed = "2.12.0")
    val upToDateResult = upToDate.post()!!
    assertEquals(409, upToDateResult.statusCode)
    assertEquals("UPDATE_NOT_AVAILABLE", upToDateResult.json().getString("code"))
    assertTrue(upToDate.starts.isEmpty())

    val busy = createHarness(OpenChamberUpdateTestSupport.entry("2.12.0"))
    busy.operations.value = OpenChamberVersionOperationStatus(
      running = true,
      operation = "update",
      fromVersion = "2.11.2",
      targetVersion = "2.12.0",
      currentVersion = "2.11.2",
    )
    val busyResult = busy.post()!!
    assertEquals(409, busyResult.statusCode)
    assertEquals("UPDATE_IN_PROGRESS", busyResult.json().getString("code"))
    assertTrue(busy.starts.isEmpty())
  }

  @Test
  fun updateStatusReportsInProgressFailureAndAppliedStates() {
    val harness = createHarness(OpenChamberUpdateTestSupport.entry("2.12.0"))
    assertEquals(200, harness.get()!!.statusCode)
    val statusUrl = "$origin/api/openchamber/update-check?appType=web&reportUsage=false&updateStatus=true"

    harness.operations.value = OpenChamberVersionOperationStatus(
      running = true,
      operation = "update",
      fromVersion = "2.11.2",
      targetVersion = "2.12.0",
      currentVersion = "2.11.2",
    )
    val running = harness.get(url = statusUrl)!!
    assertEquals(200, running.statusCode)
    assertTrue(running.json().getBoolean("available"))
    assertEquals("2.11.2", running.json().getString("currentVersion"))
    assertEquals("2.12.0", running.json().getString("version"))

    harness.operations.value = OpenChamberVersionOperationStatus(
      running = false,
      failed = true,
      operation = "update",
      fromVersion = "2.11.2",
      targetVersion = "2.12.0",
      currentVersion = "2.11.2",
      error = "npm ci exited with code 1.",
    )
    val failed = harness.get(url = statusUrl)!!
    assertEquals(503, failed.statusCode)
    assertEquals("UPDATE_INSTALL_FAILED", failed.json().getString("code"))
    assertEquals("2.11.2", failed.json().getString("currentVersion"))
    assertEquals("npm ci exited with code 1.", failed.json().getString("error"))

    harness.operations.value = OpenChamberVersionOperationStatus(
      running = false,
      failed = false,
      operation = "update",
      fromVersion = "2.11.2",
      targetVersion = "2.12.0",
      currentVersion = "2.12.0",
    )
    OpenChamberUpdateTestSupport.writeOpenChamberTree(layout.appDir, "2.12.0")
    val applied = harness.get(url = statusUrl)!!
    assertEquals(200, applied.statusCode)
    assertEquals("2.12.0", applied.json().getString("currentVersion"))
    assertFalse(applied.json().getBoolean("available"))
    assertTrue(harness.starts.isEmpty())
  }

  @Test
  fun cachedCatalogDoesNotReportFreshlyInstalledVersionAsAvailable() {
    val harness = createHarness(OpenChamberUpdateTestSupport.entry("2.12.0"))
    val first = harness.get()!!
    assertTrue(first.json().getBoolean("available"))

    OpenChamberUpdateTestSupport.writeOpenChamberTree(layout.appDir, "2.12.0")
    val second = harness.get()!!
    assertEquals(200, second.statusCode)
    assertFalse(second.json().getBoolean("available"))
    assertEquals("2.12.0", second.json().getString("currentVersion"))
  }

  @Test
  fun updateStatusReportsSwitchFailureCodeAndHandlesMissingTreeWhileRunning() {
    val harness = createHarness(OpenChamberUpdateTestSupport.entry("2.12.0"))
    val statusUrl = "$origin/api/openchamber/update-check?appType=web&reportUsage=false&updateStatus=true"
    harness.operations.value = OpenChamberVersionOperationStatus(
      running = true,
      operation = "switch",
      fromVersion = "2.11.2",
      targetVersion = "2.12.0",
      currentVersion = "2.11.2",
    )
    assertTrue(layout.appDir.deleteRecursively())
    val running = harness.get(url = statusUrl)!!
    assertEquals(200, running.statusCode)
    assertEquals("2.11.2", running.json().getString("currentVersion"))
    assertEquals("2.12.0", running.json().getString("version"))

    harness.operations.value = OpenChamberVersionOperationStatus(
      running = false,
      failed = true,
      operation = "switch",
      fromVersion = "2.11.2",
      targetVersion = "2.12.0",
      currentVersion = "2.11.2",
      error = "Health check failed.",
    )
    val failed = harness.get(url = statusUrl)!!
    assertEquals(503, failed.statusCode)
    assertEquals("UPDATE_RESTART_FAILED", failed.json().getString("code"))
    assertEquals("2.11.2", failed.json().getString("currentVersion"))
    assertEquals("Health check failed.", failed.json().getString("error"))
  }

  @Test
  fun updateInstallRequiresReadyServerAndReportsDispatchFailure() {
    val notReady = createHarness(OpenChamberUpdateTestSupport.entry("2.12.0"), readyAtStart = false)
    val rejected = notReady.post()!!
    assertEquals(503, rejected.statusCode)
    assertEquals("UPDATE_NOT_READY", rejected.json().getString("code"))
    assertTrue(notReady.starts.isEmpty())

    val failing = createHarness(
      OpenChamberUpdateTestSupport.entry("2.12.0"),
      startFailure = IllegalStateException("service unavailable"),
    )
    val failed = failing.post()!!
    assertEquals(503, failed.statusCode)
    assertEquals("UPDATE_INSTALL_FAILED", failed.json().getString("code"))
    assertTrue(failed.json().getString("error").contains("service unavailable"))
    assertTrue(failing.starts.isEmpty())
  }

  @Test
  fun interceptorMapsOnlyMatchedRequestsToWebResourceResponses() {
    val harness = createHarness(OpenChamberUpdateTestSupport.entry("2.12.0"))
    val interceptor = OpenChamberWebUpdateInterceptor(harness.endpoint) { cookieHeader }
    assertNull(interceptor.intercept(FakeWebRequest("https://example.com/api/openchamber/update-check")))
    assertNull(interceptor.intercept(FakeWebRequest("$origin/api/openchamber/release-notes")))

    val response = interceptor.intercept(
      FakeWebRequest("$origin/api/openchamber/update-check?appType=web&reportUsage=false"),
    )
    assertNotNull(response)
    assertEquals(200, response!!.statusCode)
    assertEquals("no-store", response.responseHeaders?.get("Cache-Control"))
    assertEquals("nosniff", response.responseHeaders?.get("X-Content-Type-Options"))
    val body = response.data.readBytes().toString(Charsets.UTF_8)
    assertTrue(JSONObject(body).getBoolean("available"))

    val deniedInterceptor = OpenChamberWebUpdateInterceptor(harness.endpoint) { null }
    val denied = deniedInterceptor.intercept(
      FakeWebRequest(
        "$origin/api/openchamber/update-install",
        method = "POST",
        headers = mapOf("Origin" to origin),
      ),
    )
    assertNotNull(denied)
    assertEquals(401, denied!!.statusCode)
    assertTrue(harness.starts.isEmpty())

    val installed = interceptor.intercept(
      FakeWebRequest(
        "$origin/api/openchamber/update-install",
        method = "POST",
        headers = mapOf("Cookie" to cookieHeader, "Origin" to origin),
      ),
    )
    assertNotNull(installed)
    assertEquals(200, installed!!.statusCode)
    assertTrue(JSONObject(installed.data.readBytes().toString(Charsets.UTF_8)).getBoolean("success"))
    assertEquals(listOf("2.12.0"), harness.starts)
  }
}
