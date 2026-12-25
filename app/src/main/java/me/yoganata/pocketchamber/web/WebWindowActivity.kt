package me.yoganata.pocketchamber.web

import android.Manifest
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import me.yoganata.pocketchamber.R
import me.yoganata.pocketchamber.RuntimeApplication
import me.yoganata.pocketchamber.ui.components.Logo
import me.yoganata.pocketchamber.ui.components.PrimaryButton
import me.yoganata.pocketchamber.ui.components.QuietButton
import me.yoganata.pocketchamber.ui.components.rememberLocalFileChooser
import me.yoganata.pocketchamber.ui.theme.OpenChamberPalette
import me.yoganata.pocketchamber.ui.theme.OpenChamberTheme

class WebWindowActivity : ComponentActivity() {
  private val app: RuntimeApplication
    get() = application as RuntimeApplication

  private var windowId: String = ""
  private var windowReady = false
  private var contentWebView: WebView? = null
  private var closing = false

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val launchIntent = intent
    val id = launchIntent.getStringExtra(EXTRA_WINDOW_ID).orEmpty()
    val ownerId = launchIntent.getStringExtra(EXTRA_OWNER_ID)?.takeIf { it.isNotBlank() }
    val name = launchIntent.getStringExtra(EXTRA_NAME).orEmpty()
    val url = launchIntent.getStringExtra(EXTRA_URL).orEmpty().ifBlank { "about:blank" }
    val port = launchIntent.getIntExtra(EXTRA_PORT, 0).takeIf { it in 1..65535 }
      ?: WebNavigationPolicy.localPort(url)
    if (id.isBlank() || port == null) {
      finish()
      return
    }
    if (app.webWindowStore.consumeAbortedCreate(id)) {
      finish()
      return
    }
    try {
      app.webWindowStore.registerActivity(this, id)
    } catch (_: WebWindowException) {
      finish()
      return
    }
    windowId = id
    windowReady = true
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
    )
    setContent {
      OpenChamberTheme {
        WebWindowPage(
          port = port,
          startUrl = url,
          windowId = id,
          windowName = name,
          openerId = ownerId,
          onCloseRequested = ::closeFromUser,
          onWebViewChanged = { view -> contentWebView = view },
        )
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
  }

  override fun onResume() {
    super.onResume()
    if (!windowReady) return
    app.webHostRouter.onHostResumed()
  }

  override fun onDestroy() {
    if (windowReady) {
      app.webWindowStore.onActivityDestroyed(this, windowId, isChangingConfigurations)
    }
    windowReady = false
    contentWebView = null
    super.onDestroy()
  }

  fun loadWindowUrl(url: String) {
    val target = url.takeIf { it.isNotBlank() } ?: return
    runOnUiThread {
      if (!closing && !isFinishing && !isDestroyed) {
        contentWebView?.loadUrl(target)
      }
    }
  }

  private fun closeFromUser() {
    if (closing) return
    closing = true
    val view = contentWebView
    if (view == null) {
      finish()
      return
    }
    view.evaluateJavascript("window.dispatchEvent(new Event('pagehide'));", null)
    view.postDelayed({ finish() }, PAGE_HIDE_GRACE_MS)
  }

  companion object {
    private const val EXTRA_WINDOW_ID = "windowId"
    private const val EXTRA_OWNER_ID = "ownerId"
    private const val EXTRA_NAME = "windowName"
    private const val EXTRA_URL = "windowUrl"
    private const val EXTRA_PORT = "windowPort"
    private const val PAGE_HIDE_GRACE_MS = 120L

    internal fun createOpenIntent(context: Context, window: WindowSnapshot, port: Int): Intent =
      Intent(context, WebWindowActivity::class.java).apply {
        putExtra(EXTRA_WINDOW_ID, window.id)
        window.ownerId?.let { owner -> putExtra(EXTRA_OWNER_ID, owner) }
        putExtra(EXTRA_NAME, window.name)
        putExtra(EXTRA_URL, window.url)
        putExtra(EXTRA_PORT, port)
      }
  }
}

@Composable
private fun WebWindowPage(
  port: Int,
  startUrl: String,
  windowId: String,
  windowName: String,
  openerId: String?,
  onCloseRequested: () -> Unit,
  onWebViewChanged: (WebView?) -> Unit,
) {
  val colors = OpenChamberPalette.current
  val context = LocalContext.current
  val app = context.applicationContext as RuntimeApplication
  val defaultLoadError = stringResource(R.string.web_load_error_detail)
  val sessionExpiredDetail = stringResource(R.string.web_session_expired_detail)
  var webView by remember { mutableStateOf<WebView?>(null) }
  var loading by remember { mutableStateOf(true) }
  var hasLoadedOnce by remember { mutableStateOf(false) }
  var loadError by remember { mutableStateOf<String?>(null) }
  var webViewGeneration by remember { mutableStateOf(0) }
  val notificationPermissionGate = remember { PermissionRequestGate() }
  val audioPermissionGate = remember { PermissionRequestGate() }
  val chooseFile = rememberLocalFileChooser()

  val notificationPermissionLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestPermission(),
  ) { granted -> notificationPermissionGate.complete(granted) }

  val audioPermissionLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestPermission(),
  ) { granted -> audioPermissionGate.complete(granted) }

  val hostBridge = remember(port, windowId) {
    WebHostBridge(
      context = context,
      port = port,
      requestNotificationPermission = { callback ->
        notificationPermissionGate.request(
          launch = { notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
          callback = callback,
        )
      },
      windows = app.webWindowStore,
      notifications = app.webNotificationCenter,
      pushService = app.localPushService,
      windowId = windowId,
      windowName = windowName,
      openerId = openerId,
      initialUrl = startUrl,
    )
  }

  val updateInterceptor = remember(port, app) {
    OpenChamberWebUpdateInterceptor(app.openChamberWebUpdateEndpoint(port))
  }

  val onRendererGone: (WebView) -> Unit = { deadView ->
    hostBridge.detachWebView(deadView)
    if (webView === deadView) {
      webView = null
      onWebViewChanged(null)
    }
    (deadView.parent as? ViewGroup)?.removeView(deadView)
    deadView.destroy()
    loading = true
    hasLoadedOnce = false
    loadError = null
    webViewGeneration++
  }

  val lifecycleOwner = LocalLifecycleOwner.current
  DisposableEffect(lifecycleOwner, webView) {
    val view = webView
    if (view == null) {
      onDispose { }
    } else {
      val observer = LifecycleEventObserver { _, event ->
        when (event) {
          Lifecycle.Event.ON_RESUME -> view.onResume()
          Lifecycle.Event.ON_PAUSE -> view.onPause()
          else -> Unit
        }
      }
      lifecycleOwner.lifecycle.addObserver(observer)
      if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) view.onResume()
      onDispose {
        lifecycleOwner.lifecycle.removeObserver(observer)
        view.onPause()
      }
    }
  }

  DisposableEffect(Unit) {
    onDispose {
      notificationPermissionGate.clear()
      audioPermissionGate.clear()
      hostBridge.close()
      onWebViewChanged(null)
      webView?.let { view ->
        view.stopLoading()
        view.destroy()
      }
    }
  }

  BackHandler {
    val view = webView
    if (view != null && view.canGoBack()) {
      view.goBack()
    } else {
      onCloseRequested()
    }
  }

  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(colors.background)
      .windowInsetsPadding(
        WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
      ),
  ) {
    key(webViewGeneration) {
      AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { viewContext ->
          val chromeClient = LocalWebChromeClient(
            context = viewContext,
            port = port,
            audioPermissionGate = audioPermissionGate,
            launchAudioPermission = { audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
            chooseFile = chooseFile,
          )
          WebView(viewContext).apply {
            layoutParams = ViewGroup.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT,
              ViewGroup.LayoutParams.MATCH_PARENT,
            )
            configureLocalWebView(
              view = this,
              context = viewContext,
              port = port,
              hostBridge = hostBridge,
              chromeClient = chromeClient,
              defaultErrorDetail = defaultLoadError,
              onPageStarted = { _, isLocal ->
                if (isLocal) loading = true
              },
              onPageFinished = { pageUrl ->
                if ((pageUrl != null && WebNavigationPolicy.isLocalUrl(port, pageUrl)) || pageUrl == "about:blank") {
                  loading = false
                  hasLoadedOnce = true
                  loadError = null
                }
              },
              onLoadError = { detail ->
                loading = false
                loadError = detail
              },
              onUnauthorized = {
                loading = false
                loadError = sessionExpiredDetail
              },
              onRendererGone = onRendererGone,
              requestInterceptor = updateInterceptor::intercept,
            )
            val loadTarget = if (webViewGeneration == 0) {
              startUrl
            } else {
              app.webWindowStore.registry.snapshot(windowId)?.url
                ?.takeIf { WebNavigationPolicy.isAllowedWindowUrl(port, it) } ?: startUrl
            }
            loadUrl(loadTarget)
          }.also { created ->
            webView = created
            onWebViewChanged(created)
          }
        },
      )
    }

    if (loadError == null && loading && !hasLoadedOnce) {
      Column(
        modifier = Modifier
          .fillMaxSize()
          .background(colors.background),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
      ) {
        CircularProgressIndicator(
          modifier = Modifier.size(26.dp),
          strokeWidth = 2.5.dp,
          color = colors.primary,
        )
        Spacer(Modifier.height(12.dp))
        Text(
          text = stringResource(R.string.web_loading),
          style = MaterialTheme.typography.bodyMedium,
          color = colors.mutedForeground,
        )
      }
    }

    if (loadError == null && loading && hasLoadedOnce) {
      LinearProgressIndicator(
        modifier = Modifier
          .fillMaxWidth()
          .height(3.dp)
          .align(Alignment.TopStart),
        color = colors.primary,
        trackColor = ComposeColor.Transparent,
      )
    }

    loadError?.let { errorDetail ->
      Column(
        modifier = Modifier
          .fillMaxSize()
          .background(colors.background)
          .verticalScroll(rememberScrollState())
          .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
      ) {
        Logo(size = 64.dp, contentDescription = null)
        Spacer(Modifier.height(16.dp))
        Text(
          text = stringResource(R.string.web_load_error_title),
          style = MaterialTheme.typography.headlineSmall,
          color = colors.foreground,
          textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
          text = errorDetail,
          style = MaterialTheme.typography.bodyMedium,
          color = colors.mutedForeground,
          textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(18.dp))
        PrimaryButton(
          text = stringResource(R.string.web_reload),
          onClick = {
            loadError = null
            loading = true
            hasLoadedOnce = false
            webView?.reload()
          },
        )
        Spacer(Modifier.height(10.dp))
        QuietButton(
          text = stringResource(R.string.web_window_close),
          onClick = onCloseRequested,
          modifier = Modifier.heightIn(min = 48.dp),
        )
      }
    }
  }
}
