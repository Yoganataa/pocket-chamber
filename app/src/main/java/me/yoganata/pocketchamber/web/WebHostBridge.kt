package me.yoganata.pocketchamber.web

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.WebView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import me.yoganata.pocketchamber.R
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

class WebBridgeException(val errorName: String, message: String) : Exception(message)

class WebHostBridge(
  private val context: Context,
  private val port: Int,
  private val requestNotificationPermission: ((Boolean) -> Unit) -> Unit,
  private val windows: WebWindowStore,
  private val notifications: WebNotificationCenter = WebNotificationCenter(context),
  private val pushService: LocalPushService? = null,
  private val windowId: String = WebWindowRegistry.MAIN_WINDOW_ID,
  private val windowName: String = "",
  private val openerId: String? = null,
  private val initialUrl: String = "",
) : WebViewCompat.WebMessageListener, HostBridgeTarget, WindowListener, AutoCloseable {
  private val appContext = context.applicationContext
  private val mainHandler = Handler(Looper.getMainLooper())
  private val fileExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, "web-file-transfer").apply { isDaemon = true }
  }
  private val disposed = AtomicBoolean(false)
  private val fileStore = WebFileStore(appContext)
  private val origin = WebFilePolicy.localOrigin(port)
  private var webView: WebView? = null
  private var scriptHandler: ScriptHandler? = null
  private var lastPermission = notifications.initialPermission()
  private var pageReady = false
  private var windowRegistered = false
  private val pendingEvents = ArrayDeque<String>()

  fun attach(view: WebView) {
    if (disposed.get()) return
    if (webView != null && webView !== view) {
      try {
        scriptHandler?.remove()
      } catch (error: RuntimeException) {
        Log.w(TAG, "Unable to remove the previous host bridge script.", error)
      }
      scriptHandler = null
    }
    windows.notePort(port)
    webView = view
    pageReady = false
    pendingEvents.clear()
    if (
      !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
      !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
    ) {
      Log.w(TAG, "Android System WebView does not support the local host bridge.")
      return
    }
    try {
      WebViewCompat.addWebMessageListener(view, JS_OBJECT, setOf(origin), this)
    } catch (error: RuntimeException) {
      Log.w(TAG, "Unable to register the local host message listener.", error)
      return
    }
    registerWindow()
    lastPermission = notifications.initialPermission()
    installScript(view)
    try {
      fileExecutor.execute { fileStore.cleanupShareCache() }
    } catch (error: RejectedExecutionException) {
      Log.w(TAG, "Unable to schedule share cache cleanup.", error)
    }
  }

  /** Detaches a dead WebView before the UI replaces it after a renderer crash. */
  fun detachWebView(view: WebView) {
    if (disposed.get() || webView !== view) return
    try {
      scriptHandler?.remove()
    } catch (error: RuntimeException) {
      Log.w(TAG, "Unable to remove the host bridge script from a dead WebView.", error)
    }
    scriptHandler = null
    webView = null
    pageReady = false
    pendingEvents.clear()
  }

  fun downloadUrl(url: String, fileName: String) {
    if (disposed.get()) return
    mainHandler.post {
      if (disposed.get()) return@post
      val view = webView ?: return@post
      try {
        view.evaluateJavascript(
          "(function(){var d=window.__localHostDownloadUrl;" +
            "if(typeof d==='function'){d(${JSONObject.quote(url)},${JSONObject.quote(fileName)});}})()",
          null,
        )
      } catch (error: RuntimeException) {
        Log.w(TAG, "Unable to start download.", error)
      }
    }
  }

  override fun syncNotificationPermission() {
    if (disposed.get()) return
    val current = notifications.initialPermission()
    if (current == lastPermission) return
    lastPermission = current
    emit("notification.permission", JSONObject().put("permission", current))
  }

  fun onPageStarted() {
    pageReady = false
  }

  fun updateLocation(url: String) {
    if (disposed.get() || !windowRegistered) return
    windows.registry.updateLocation(windowId, url)
  }

  override fun onWindowEvent(event: String, window: WindowSnapshot) {
    emit(event, windowPayload(window))
  }

  override fun dispatchNotificationClick(click: WebNotificationClick) {
    if (disposed.get()) return
    val payload = JSONObject().apply {
      put("id", click.id)
      if (!click.url.isNullOrBlank()) put("url", click.url)
    }
    emit("notification.click", payload)
  }

  override fun onPostMessage(
    view: WebView,
    message: WebMessageCompat,
    sourceOrigin: Uri,
    isMainFrame: Boolean,
    replyProxy: JavaScriptReplyProxy,
  ) {
    if (disposed.get() || !isMainFrame) return
    if (message.type != WebMessageCompat.TYPE_STRING) return
    if (!isSameLocalOrigin(sourceOrigin)) return
    val raw = message.data ?: return
    if (raw.length > MAX_MESSAGE_LENGTH) return
    val request = try {
      JSONObject(raw)
    } catch (error: JSONException) {
      return
    }
    val method = request.optString("method")
    if (method == "bridge.ready") {
      onBridgeReady()
      return
    }
    val id = request.optString("id").takeIf { value -> value.isNotBlank() }
    val params = request.optJSONObject("params") ?: JSONObject()
    try {
      when (method) {
        "notification.requestPermission" -> handleNotificationPermission(requireId(id))
        "notification.show" -> handleNotificationShow(requireId(id), params)
        "notification.close" -> handleNotificationClose(requireId(id), params)
        "clipboard.readText" -> {
          requireId(id)
          respond(id, readClipboardText())
        }
        "clipboard.writeText" -> {
          requireId(id)
          writeClipboardText(params.optString("text", ""))
          respond(id, null)
        }
        "file.begin" -> handleFileBegin(requireId(id), params)
        "file.chunk" -> handleFileChunk(requireId(id), params)
        "file.end" -> handleFileEnd(requireId(id), params)
        "file.abort" -> handleFileAbort(requireId(id), params)
        "share.open" -> handleShareOpen(requireId(id), params)
        "push.getSubscription" -> {
          requireId(id)
          respond(id, pushService?.getSubscription() ?: JSONObject.NULL)
        }
        "push.subscribe" -> handlePushSubscribe(requireId(id), params)
        "push.unsubscribe" -> handlePushUnsubscribe(requireId(id), params)
        "window.open" -> handleWindowOpen(requireId(id), params)
        "window.openExternal" -> handleWindowOpenExternal(requireId(id), params)
        "window.setLocation" -> handleWindowSetLocation(requireId(id), params)
        "window.close" -> handleWindowClose(requireId(id), params)
        "window.focus" -> handleWindowFocus(requireId(id), params)
        "ui.toast" -> handleUiToast(requireId(id), params)
        else -> throw WebBridgeException("NotSupportedError", "Unknown host method.")
      }
    } catch (error: WebWindowException) {
      respondError(id, error.errorName, error.message ?: "Window request failed.")
    } catch (error: WebBridgeException) {
      respondError(id, error.errorName, error.message ?: "Request failed.")
    } catch (error: Exception) {
      respondError(id, "Error", error.message ?: "Request failed.")
    }
  }

  override fun close() {
    if (!disposed.compareAndSet(false, true)) return
    pageReady = false
    pendingEvents.clear()
    scriptHandler?.remove()
    scriptHandler = null
    webView = null
    if (windowRegistered) {
      windowRegistered = false
      windows.registry.closeWindow(windowId)
    }
    mainHandler.removeCallbacksAndMessages(null)
    try {
      fileExecutor.execute { fileStore.closeAll() }
    } catch (error: RejectedExecutionException) {
      Log.w(TAG, "Unable to schedule file transfer cleanup.", error)
    }
    fileExecutor.shutdown()
  }

  private fun handleNotificationPermission(id: String) {
    val current = notifications.initialPermission()
    if (current != "default") {
      respond(id, finalizeNotificationPermission(current == "granted"))
      return
    }
    val needsRuntimePermission = Build.VERSION.SDK_INT >= 33 &&
      ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    if (needsRuntimePermission) {
      requestNotificationPermission { granted ->
        if (disposed.get()) return@requestNotificationPermission
        respond(id, finalizeNotificationPermission(granted))
      }
    } else {
      respond(id, finalizeNotificationPermission(notifications.areNotificationsAllowed()))
    }
  }

  private fun finalizeNotificationPermission(granted: Boolean): String {
    val permission = notifications.recordPermissionRequest(granted)
    val current = notifications.initialPermission()
    if (current != lastPermission) {
      lastPermission = current
      emit("notification.permission", JSONObject().put("permission", current))
    }
    return permission
  }

  private fun handleNotificationShow(id: String, params: JSONObject) {
    val targetId = requireString(params, "id")
    val title = params.optString("title", "")
    val body = params.optString("body", "")
    val tag = params.optString("tag", "")
    val silent = params.optBoolean("silent", false)
    val url = params.optString("dataUrl", "").takeIf { value -> value.isNotBlank() }
    if (!notifications.show(targetId, title, body, tag, silent, url)) {
      throw WebBridgeException("NotAllowedError", "Notifications are not allowed.")
    }
    respond(id, true)
  }

  private fun handleNotificationClose(id: String, params: JSONObject) {
    notifications.close(requireString(params, "id"))
    respond(id, true)
  }

  private fun handleFileBegin(id: String, params: JSONObject) {
    val transferId = requireString(params, "transferId")
    val purpose = requireString(params, "purpose")
    if (!params.has("size")) {
      throw WebBridgeException("TypeError", "Missing file size.")
    }
    val expectedBytes = params.optLong("size", -1L)
    val name = params.optString("name", "")
    val mime = params.optString("mime", "")
    launchFileOperation(id) {
      fileStore.begin(transferId, purpose, name, mime, expectedBytes)
      null
    }
  }

  private fun handleFileChunk(id: String, params: JSONObject) {
    val transferId = requireString(params, "transferId")
    val data = params.opt("data") as? String
      ?: throw WebBridgeException("TypeError", "Missing file chunk data.")
    launchFileOperation(id) {
      fileStore.writeChunk(transferId, data)
      null
    }
  }

  private fun handleFileEnd(id: String, params: JSONObject) {
    val transferId = requireString(params, "transferId")
    launchFileOperation(
      id,
      mainAction = { result ->
        val finished = result as WebFileStore.FinishedFile
        if (finished.purpose == WebFileStore.PURPOSE_DOWNLOAD) {
          Toast.makeText(
            appContext,
            appContext.getString(R.string.web_download_saved, finished.name),
            Toast.LENGTH_SHORT,
          ).show()
        }
        respond(id, null)
      },
    ) {
      fileStore.finish(transferId)
    }
  }

  private fun handleFileAbort(id: String, params: JSONObject) {
    val transferId = requireString(params, "transferId")
    launchFileOperation(id) {
      fileStore.abort(transferId)
      null
    }
  }

  private fun handleShareOpen(id: String, params: JSONObject) {
    val idsArray = params.optJSONArray("ids")
    val ids = mutableListOf<String>()
    if (idsArray != null) {
      for (index in 0 until idsArray.length()) {
        val value = idsArray.optString(index, "")
        if (value.isNotBlank()) ids.add(value)
      }
    }
    val title = params.optString("title", "")
    val text = params.optString("text", "")
    val url = params.optString("url", "")
    launchFileOperation(
      id,
      mainAction = { result ->
        val prepared = result as WebFileStore.PreparedShare
        launchShareSheet(prepared.intent)
        respond(id, null)
      },
    ) {
      fileStore.prepareShare(ids, title, text, url)
    }
  }

  private fun handlePushSubscribe(id: String, params: JSONObject) {
    val service = pushService
      ?: throw WebBridgeException("NotSupportedError", "Local push is unavailable.")
    val key = params.optString("applicationServerKey", "").takeIf { it.isNotBlank() }
    val subscription = try {
      service.subscribe(key)
    } catch (error: IllegalArgumentException) {
      throw WebBridgeException("InvalidAccessError", error.message ?: "Invalid applicationServerKey.")
    } catch (error: IllegalStateException) {
      throw WebBridgeException("InvalidStateError", error.message ?: "Local push is unavailable.")
    }
    respond(id, subscription)
  }

  private fun handlePushUnsubscribe(id: String, params: JSONObject) {
    val service = pushService
      ?: throw WebBridgeException("NotSupportedError", "Local push is unavailable.")
    val endpoint = params.optString("endpoint", "").takeIf { it.isNotBlank() }
    respond(id, service.unsubscribe(endpoint))
  }

  private fun handleUiToast(id: String, params: JSONObject) {
    if (params.optString("code") == "downloadFailed") {
      Toast.makeText(appContext, R.string.web_download_failed, Toast.LENGTH_SHORT).show()
    }
    respond(id, null)
  }

  private fun handleWindowOpen(id: String, params: JSONObject) {
    val requestedName = params.optString("name", "")
    val existingId = params.optString("existingId", "").takeIf { it.isNotBlank() }
    val rawUrl = params.optString("url", "")
    val url = if (rawUrl.isBlank()) {
      if (existingId == null) "about:blank" else ""
    } else {
      WebNavigationPolicy.normalizeWindowUrl(port, rawUrl)
        ?: throw WebBridgeException("SecurityError", "Popup URL must stay on the local origin.")
    }
    val snapshot = if (existingId != null) {
      windows.registry.reuse(
        requesterId = windowId,
        targetId = existingId,
        name = requestedName,
        url = url.ifEmpty { null },
      )
    } else {
      windows.registry.open(
        requesterId = windowId,
        windowId = requireString(params, "windowId"),
        name = requestedName,
        url = url,
      )
    }
    respond(id, windowPayload(snapshot))
  }

  private fun handleWindowSetLocation(id: String, params: JSONObject) {
    val url = params.optString("url", "")
    if (url.isEmpty() || !WebNavigationPolicy.isAllowedWindowUrl(port, url)) {
      throw WebBridgeException("SecurityError", "Window location must stay on the local origin.")
    }
    windows.registry.updateLocation(windowId, url)
    respond(id, null)
  }

  private fun handleWindowOpenExternal(id: String, params: JSONObject) {
    val rawUrl = requireString(params, "url")
    if (!WebNavigationPolicy.isExternalBrowserUrl(port, rawUrl)) {
      throw WebBridgeException("SecurityError", "Only external browser links can leave the app.")
    }
    launchExternalIntent(appContext, Uri.parse(rawUrl))
    respond(id, null)
  }

  private fun handleWindowClose(id: String, params: JSONObject) {
    val targetId = params.optString("targetId", "").takeIf { it.isNotBlank() } ?: windowId
    windows.registry.closeByRequest(windowId, targetId)
    respond(id, null)
  }

  private fun handleWindowFocus(id: String, params: JSONObject) {
    val targetId = params.optString("targetId", "").takeIf { it.isNotBlank() } ?: windowId
    windows.registry.focusByRequest(windowId, targetId)
    respond(id, null)
  }

  private fun registerWindow() {
    if (windowRegistered) return
    try {
      if (windowId == WebWindowRegistry.MAIN_WINDOW_ID) {
        windows.registry.registerMain(this, initialUrl)
      } else {
        windows.registry.registerPopup(
          windowId = windowId,
          ownerId = openerId,
          name = windowName,
          url = initialUrl.ifBlank { "about:blank" },
          listener = this,
        )
      }
      windowRegistered = true
    } catch (error: WebWindowException) {
      Log.w(TAG, "Unable to register browser window $windowId.", error)
    }
  }

  private fun launchShareSheet(intent: Intent) {
    try {
      if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      context.startActivity(intent)
    } catch (error: ActivityNotFoundException) {
      throw WebBridgeException("NotSupportedError", "No app can share this file.")
    }
  }

  private fun readClipboardText(): String {
    val manager = appContext.getSystemService(ClipboardManager::class.java) ?: return ""
    val clip = manager.primaryClip ?: return ""
    if (clip.itemCount == 0) return ""
    return clip.getItemAt(0).coerceToText(appContext)?.toString() ?: ""
  }

  private fun writeClipboardText(text: String) {
    val manager = appContext.getSystemService(ClipboardManager::class.java)
      ?: throw WebBridgeException("NotSupportedError", "Clipboard is unavailable.")
    try {
      manager.setPrimaryClip(ClipData.newPlainText("text", text))
    } catch (error: SecurityException) {
      throw WebBridgeException("NotAllowedError", "Clipboard write was denied.")
    }
  }

  private fun launchFileOperation(
    id: String,
    mainAction: ((Any?) -> Unit)? = null,
    block: () -> Any?,
  ) {
    if (disposed.get()) {
      respondError(id, "InvalidStateError", "Host is shutting down.")
      return
    }
    try {
      fileExecutor.execute {
        if (disposed.get()) return@execute
        val result: Any?
        try {
          result = block()
        } catch (error: WebBridgeException) {
          mainHandler.post {
            if (!disposed.get()) respondError(id, error.errorName, error.message ?: "File operation failed.")
          }
          return@execute
        } catch (error: Exception) {
          mainHandler.post {
            if (!disposed.get()) respondError(id, "NotReadableError", error.message ?: "File operation failed.")
          }
          return@execute
        }
        mainHandler.post {
          if (disposed.get()) return@post
          try {
            if (mainAction != null) {
              mainAction(result)
            } else {
              respond(id, result)
            }
          } catch (error: WebBridgeException) {
            respondError(id, error.errorName, error.message ?: "Request failed.")
          } catch (error: Exception) {
            respondError(id, "Error", error.message ?: "Request failed.")
          }
        }
      }
    } catch (error: RejectedExecutionException) {
      respondError(id, "InvalidStateError", "Host is shutting down.")
    }
  }

  private fun installScript(view: WebView) {
    val template = try {
      context.resources.openRawResource(R.raw.web_host_bridge).bufferedReader(Charsets.UTF_8).use { reader ->
        reader.readText()
      }
    } catch (error: Exception) {
      Log.e(TAG, "Unable to read the host bridge script.", error)
      return
    }
    val opener = windows.registry.opener(windowId)?.takeIf { it.alive }
    val openerJson = opener?.let(::windowReference)?.toString() ?: "null"
    val childrenJson = JSONArray().apply {
      windows.registry.children(windowId).forEach { child -> put(windowReference(child)) }
    }.toString()
    val script = template
      .replace(PERMISSION_PLACEHOLDER, JSONObject.quote(lastPermission))
      .replace(PRESERVE_SURFACE_PLACEHOLDER, WebNavigationPolicy.usesDesktopSurface(initialUrl).toString())
      .replace(WINDOW_ID_PLACEHOLDER, JSONObject.quote(windowId))
      .replace(WINDOW_NAME_PLACEHOLDER, JSONObject.quote(windowName))
      .replace(OPENER_PLACEHOLDER, openerJson)
      .replace(INITIAL_WINDOWS_PLACEHOLDER, childrenJson)
    scriptHandler?.remove()
    try {
      scriptHandler = WebViewCompat.addDocumentStartJavaScript(view, script, setOf(origin))
    } catch (error: RuntimeException) {
      Log.w(TAG, "Unable to install the local host bridge script.", error)
    }
  }

  private fun isSameLocalOrigin(uri: Uri): Boolean =
    uri.scheme.equals("http", ignoreCase = true) &&
      uri.host == "127.0.0.1" &&
      uri.port == port &&
      uri.userInfo == null

  private fun requireId(id: String?): String =
    id ?: throw WebBridgeException("TypeError", "Missing request id.")

  private fun requireString(params: JSONObject, key: String): String {
    val value = params.optString(key, "")
    if (value.isEmpty()) throw WebBridgeException("TypeError", "Missing $key.")
    return value
  }

  private fun windowPayload(snapshot: WindowSnapshot): JSONObject =
    JSONObject().apply {
      put("windowId", snapshot.id)
      put("name", snapshot.name)
      put("href", snapshot.url)
      put("closed", !snapshot.alive)
    }

  private fun windowReference(snapshot: WindowSnapshot): JSONObject =
    JSONObject().apply {
      put("id", snapshot.id)
      put("name", snapshot.name)
      put("href", snapshot.url)
    }

  private fun respond(id: String?, result: Any?) {
    if (id == null || disposed.get()) return
    val response = JSONObject().apply {
      put("kind", "response")
      put("id", id)
      put("ok", true)
      put("result", result ?: JSONObject.NULL)
    }
    deliver(response.toString())
  }

  private fun respondError(id: String?, name: String, message: String) {
    if (id == null || disposed.get()) return
    val response = JSONObject().apply {
      put("kind", "response")
      put("id", id)
      put("ok", false)
      put(
        "error",
        JSONObject().apply {
          put("name", name)
          put("message", message)
        },
      )
    }
    deliver(response.toString())
  }

  private fun onBridgeReady() {
    if (disposed.get() || pageReady) return
    pageReady = true
    while (pendingEvents.isNotEmpty()) {
      deliver(pendingEvents.removeFirst())
    }
    val current = notifications.initialPermission()
    lastPermission = current
    deliver(buildEvent("notification.permission", JSONObject().put("permission", current)))
  }

  private fun buildEvent(event: String, payload: JSONObject): String =
    JSONObject().apply {
      put("kind", "event")
      put("event", event)
      put("payload", payload)
    }.toString()

  private fun emit(event: String, payload: JSONObject) {
    if (disposed.get()) return
    val message = buildEvent(event, payload)
    if (pageReady) {
      deliver(message)
    } else {
      pendingEvents.addLast(message)
      while (pendingEvents.size > MAX_PENDING_EVENTS) {
        pendingEvents.removeFirst()
      }
    }
  }

  private fun deliver(json: String) {
    if (disposed.get()) return
    if (Looper.myLooper() != Looper.getMainLooper()) {
      mainHandler.post { deliver(json) }
      return
    }
    val view = webView ?: return
    try {
      view.evaluateJavascript(
        "window.__localHostReceive && window.__localHostReceive(${JSONObject.quote(json)})",
        null,
      )
    } catch (error: RuntimeException) {
      Log.w(TAG, "Unable to deliver host bridge message.", error)
    }
  }

  companion object {
    private const val TAG = "WebHostBridge"
    private const val JS_OBJECT = "localHostBridge"
    private const val PERMISSION_PLACEHOLDER = "__INITIAL_NOTIFICATION_PERMISSION__"
    private const val PRESERVE_SURFACE_PLACEHOLDER = "__PRESERVE_DESKTOP_SURFACE__"
    private const val WINDOW_ID_PLACEHOLDER = "__WINDOW_ID__"
    private const val WINDOW_NAME_PLACEHOLDER = "__WINDOW_NAME__"
    private const val OPENER_PLACEHOLDER = "__WINDOW_OPENER__"
    private const val INITIAL_WINDOWS_PLACEHOLDER = "__INITIAL_WINDOWS__"
    private const val MAX_MESSAGE_LENGTH = 8 * 1024 * 1024
    private const val MAX_PENDING_EVENTS = 32
  }
}
