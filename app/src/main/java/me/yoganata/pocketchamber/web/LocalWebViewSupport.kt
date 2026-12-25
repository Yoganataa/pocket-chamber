package me.yoganata.pocketchamber.web

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.content.ContextCompat

@SuppressLint("SetJavaScriptEnabled")
fun applyHardenedWebViewSettings(view: WebView) {
  WebView.setWebContentsDebuggingEnabled(false)
  CookieManager.getInstance().setAcceptCookie(true)
  CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
  view.isFocusable = true
  view.isFocusableInTouchMode = true
  view.viewTreeObserver.addOnWindowFocusChangeListener { hasFocus ->
    if (hasFocus) view.requestFocus()
  }
  with(view.settings) {
    javaScriptEnabled = true
    domStorageEnabled = true
    @Suppress("DEPRECATION")
    databaseEnabled = true
    allowFileAccess = false
    allowContentAccess = false
    @Suppress("DEPRECATION")
    allowFileAccessFromFileURLs = false
    @Suppress("DEPRECATION")
    allowUniversalAccessFromFileURLs = false
    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
    javaScriptCanOpenWindowsAutomatically = false
    setSupportMultipleWindows(false)
    builtInZoomControls = false
    displayZoomControls = false
    setGeolocationEnabled(false)
    safeBrowsingEnabled = true
    cacheMode = WebSettings.LOAD_DEFAULT
  }
}

fun configureLocalWebView(
  view: WebView,
  context: Context,
  port: Int,
  hostBridge: WebHostBridge,
  chromeClient: WebChromeClient,
  defaultErrorDetail: String,
  onPageStarted: (String?, Boolean) -> Unit,
  onPageFinished: (String?) -> Unit,
  onLoadError: (String) -> Unit,
  onUnauthorized: () -> Unit,
  onRendererGone: (WebView) -> Unit,
  requestInterceptor: ((WebResourceRequest) -> WebResourceResponse?)? = null,
) {
  view.setBackgroundColor(android.graphics.Color.TRANSPARENT)
  applyHardenedWebViewSettings(view)
  view.post {
    if (view.hasWindowFocus()) view.requestFocus()
  }
  view.webViewClient = LocalWebViewClient(
    context = context,
    port = port,
    hostBridge = hostBridge,
    defaultErrorDetail = defaultErrorDetail,
    onPageStarted = onPageStarted,
    onPageFinished = onPageFinished,
    onLoadError = onLoadError,
    onUnauthorized = onUnauthorized,
    onRendererGone = onRendererGone,
    requestInterceptor = requestInterceptor,
  )
  view.webChromeClient = chromeClient
  installLocalDownloadListener(view, context, port, hostBridge)
  hostBridge.attach(view)
}

class LocalWebChromeClient(
  private val context: Context,
  private val port: Int,
  private val audioPermissionGate: PermissionRequestGate,
  private val launchAudioPermission: () -> Unit,
  private val chooseFile: (ValueCallback<Array<Uri>>?, WebChromeClient.FileChooserParams?) -> Boolean,
) : WebChromeClient() {
  override fun onShowFileChooser(
    view: WebView?,
    filePathCallback: ValueCallback<Array<Uri>>?,
    fileChooserParams: FileChooserParams?,
  ): Boolean = chooseFile(filePathCallback, fileChooserParams)

  override fun onPermissionRequest(request: PermissionRequest?) {
    handleLocalPermissionRequest(context, port, request, audioPermissionGate, launchAudioPermission)
  }
}

class LocalWebViewClient(
  private val context: Context,
  private val port: Int,
  private val hostBridge: WebHostBridge,
  private val defaultErrorDetail: String,
  private val onPageStarted: (String?, Boolean) -> Unit,
  private val onPageFinished: (String?) -> Unit,
  private val onLoadError: (String) -> Unit,
  private val onUnauthorized: () -> Unit,
  private val onRendererGone: (WebView) -> Unit,
  private val requestInterceptor: ((WebResourceRequest) -> WebResourceResponse?)? = null,
) : WebViewClient() {
  override fun shouldOverrideUrlLoading(view: WebView, request: android.webkit.WebResourceRequest): Boolean =
    openOrBlockNavigation(context, request.url, port)

  override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
    requestInterceptor?.invoke(request)

  override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
    Log.w("LocalWebViewClient", "WebView renderer gone (crashed=${detail?.didCrash()})")
    if (view != null) onRendererGone(view)
    return true
  }

  override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
    hostBridge.onPageStarted()
    if (url != null) hostBridge.updateLocation(url)
    onPageStarted(url, url != null && WebNavigationPolicy.isLocalUrl(port, url))
  }

  override fun onPageFinished(view: WebView, url: String?) {
    if (url != null) hostBridge.updateLocation(url)
    onPageFinished(url)
  }

  override fun onReceivedError(
    view: WebView,
    request: android.webkit.WebResourceRequest,
    error: android.webkit.WebResourceError,
  ) {
    if (!request.isForMainFrame) return
    val detail = error.description?.toString()?.takeIf { it.isNotBlank() } ?: defaultErrorDetail
    onLoadError(detail)
  }

  override fun onReceivedHttpError(
    view: WebView,
    request: android.webkit.WebResourceRequest,
    errorResponse: android.webkit.WebResourceResponse,
  ) {
    if (!request.isForMainFrame) return
    if (errorResponse.statusCode == 401) {
      onUnauthorized()
      return
    }
    if (errorResponse.statusCode >= 400) {
      val reason = errorResponse.reasonPhrase?.takeIf { it.isNotBlank() }
      val detail = if (reason == null) {
        "HTTP ${errorResponse.statusCode}"
      } else {
        "HTTP ${errorResponse.statusCode} $reason"
      }
      onLoadError(detail)
    }
  }
}

fun openOrBlockNavigation(context: Context, uri: Uri, port: Int): Boolean {
  return when (WebNavigationPolicy.classify(port, uri.toString())) {
    NavigationAction.LOCAL, NavigationAction.INTERNAL -> false
    NavigationAction.EXTERNAL -> {
      launchExternalIntent(context, uri)
      true
    }
    NavigationAction.BLOCK -> true
  }
}

fun launchExternalIntent(context: Context, uri: Uri): Boolean {
  val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  return try {
    context.startActivity(intent)
    true
  } catch (_: ActivityNotFoundException) {
    false
  } catch (_: SecurityException) {
    false
  }
}

fun installLocalDownloadListener(
  view: WebView,
  context: Context,
  port: Int,
  hostBridge: WebHostBridge,
) {
  view.setDownloadListener { downloadUrl, _, contentDisposition, _, _ ->
    val pageIsLocal = WebNavigationPolicy.isLocalUrl(port, view.url)
    val scheme = Uri.parse(downloadUrl).scheme?.lowercase()
    if (
      pageIsLocal &&
      (WebNavigationPolicy.isLocalUrl(port, downloadUrl) || scheme == "blob" || scheme == "data")
    ) {
      hostBridge.downloadUrl(
        downloadUrl,
        WebFilePolicy.fileNameFromDisposition(contentDisposition),
      )
      return@setDownloadListener
    }
    if (scheme == "http" || scheme == "https") {
      openOrBlockNavigation(context, Uri.parse(downloadUrl), port)
    }
  }
}

fun handleLocalPermissionRequest(
  context: Context,
  port: Int,
  request: PermissionRequest?,
  gate: PermissionRequestGate,
  launchAudioPermission: () -> Unit,
) {
  if (request == null) return
  val resources = request.resources
  val asksOnlyForAudio = resources != null &&
    resources.isNotEmpty() &&
    resources.all { resource -> resource == PermissionRequest.RESOURCE_AUDIO_CAPTURE }
  if (!asksOnlyForAudio || !WebNavigationPolicy.isLocalUrl(port, request.origin?.toString())) {
    request.deny()
    return
  }
  if (
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
    PackageManager.PERMISSION_GRANTED
  ) {
    request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
    return
  }
  gate.request(
    launch = launchAudioPermission,
    callback = { granted ->
      try {
        if (granted) {
          request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
        } else {
          request.deny()
        }
      } catch (_: IllegalStateException) {
        // The page already dismissed the permission request.
      }
    },
  )
}
