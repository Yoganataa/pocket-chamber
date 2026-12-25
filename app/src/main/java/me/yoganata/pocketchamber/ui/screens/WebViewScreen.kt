package me.yoganata.pocketchamber.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.key
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt
import me.yoganata.pocketchamber.R
import me.yoganata.pocketchamber.RuntimeApplication
import me.yoganata.pocketchamber.runtime.EngineState
import me.yoganata.pocketchamber.runtime.LogLine
import me.yoganata.pocketchamber.ui.app.WebAuthState
import me.yoganata.pocketchamber.ui.components.AppCard
import me.yoganata.pocketchamber.ui.components.DividerLine
import me.yoganata.pocketchamber.ui.components.LogPanel
import me.yoganata.pocketchamber.ui.components.Logo
import me.yoganata.pocketchamber.ui.components.PrimaryButton
import me.yoganata.pocketchamber.ui.components.QuietButton
import me.yoganata.pocketchamber.ui.components.SecondaryButton
import me.yoganata.pocketchamber.ui.components.StatusChip
import me.yoganata.pocketchamber.ui.theme.AppShapes
import me.yoganata.pocketchamber.ui.theme.Dimens
import me.yoganata.pocketchamber.ui.theme.JetBrainsMono
import me.yoganata.pocketchamber.ui.theme.OpenChamberPalette
import me.yoganata.pocketchamber.ui.components.rememberLocalFileChooser
import me.yoganata.pocketchamber.web.LocalWebChromeClient
import me.yoganata.pocketchamber.web.OpenChamberWebUpdateInterceptor
import me.yoganata.pocketchamber.web.PermissionRequestGate
import me.yoganata.pocketchamber.web.WebHostBridge
import me.yoganata.pocketchamber.web.WebNavigationPolicy
import me.yoganata.pocketchamber.web.WebWindowRegistry
import me.yoganata.pocketchamber.web.configureLocalWebView

@Composable
fun WebHost(
  authState: WebAuthState,
  active: Boolean,
  onRetryAuth: (Int) -> Unit,
  onRequestRestart: () -> Unit,
  onOpenControls: () -> Unit,
  onExit: () -> Unit,
) {
  when (authState) {
    WebAuthState.Idle -> SigningInScreen(port = null)
    is WebAuthState.SigningIn -> SigningInScreen(port = authState.port)
    is WebAuthState.Failed -> AuthFailedScreen(
      message = authState.message,
      onRetry = { onRetryAuth(authState.port) },
      onRestartServer = onRequestRestart,
    )
    is WebAuthState.Authenticated -> key(authState.port) {
      WebContent(
        port = authState.port,
        active = active,
        onOpenControls = onOpenControls,
        onExit = onExit,
        onSessionExpired = { onRetryAuth(authState.port) },
      )
    }
  }
}

@Composable
private fun SigningInScreen(port: Int?) {
  val colors = OpenChamberPalette.current
  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(colors.background)
      .systemBarsPadding(),
  ) {
    Column(
      modifier = Modifier
        .align(Alignment.Center)
        .fillMaxWidth()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 24.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center,
    ) {
      Logo(size = 88.dp, contentDescription = null)
      Spacer(Modifier.height(22.dp))
      CircularProgressIndicator(
        modifier = Modifier.size(26.dp),
        strokeWidth = 2.5.dp,
        color = colors.primary,
      )
      Spacer(Modifier.height(16.dp))
      Text(
        text = stringResource(R.string.web_signing_in),
        style = MaterialTheme.typography.titleLarge,
        color = colors.foreground,
        textAlign = TextAlign.Center,
      )
      if (port != null) {
        Spacer(Modifier.height(6.dp))
        Text(
          text = stringResource(R.string.web_signing_in_detail, port),
          style = MaterialTheme.typography.bodySmall,
          color = colors.mutedForeground,
          textAlign = TextAlign.Center,
        )
      }
    }
  }
}

@Composable
private fun AuthFailedScreen(
  message: String,
  onRetry: () -> Unit,
  onRestartServer: () -> Unit,
) {
  val colors = OpenChamberPalette.current
  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(colors.background)
      .systemBarsPadding(),
  ) {
    Column(
      modifier = Modifier
        .align(Alignment.Center)
        .fillMaxWidth()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 24.dp, vertical = 20.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Logo(size = 76.dp, contentDescription = null)
      Spacer(Modifier.height(20.dp))
      Text(
        text = stringResource(R.string.web_auth_failed_title),
        style = MaterialTheme.typography.headlineSmall,
        color = colors.foreground,
        textAlign = TextAlign.Center,
      )
      Spacer(Modifier.height(8.dp))
      Text(
        text = stringResource(R.string.web_auth_failed_hint),
        style = MaterialTheme.typography.bodyMedium,
        color = colors.mutedForeground,
        textAlign = TextAlign.Center,
      )
      Spacer(Modifier.height(16.dp))
      AppCard(borderColor = colors.error) {
        Text(
          text = message,
          style = MaterialTheme.typography.bodyMedium,
          color = colors.foreground,
        )
      }
      Spacer(Modifier.height(20.dp))
      PrimaryButton(text = stringResource(R.string.web_try_again), onClick = onRetry)
      Spacer(Modifier.height(10.dp))
      SecondaryButton(
        text = stringResource(R.string.web_restart_server),
        onClick = onRestartServer,
      )
    }
  }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun WebContent(
  port: Int,
  active: Boolean,
  onOpenControls: () -> Unit,
  onExit: () -> Unit,
  onSessionExpired: () -> Unit,
) {
  val colors = OpenChamberPalette.current
  val context = LocalContext.current
  val url = "http://127.0.0.1:$port"
  var webView by remember { mutableStateOf<WebView?>(null) }
  var loadedUrl by remember { mutableStateOf<String?>(null) }
  var loading by remember { mutableStateOf(true) }
  var hasLoadedOnce by remember { mutableStateOf(false) }
  var loadError by remember { mutableStateOf<String?>(null) }
  var webViewGeneration by remember { mutableStateOf(0) }
  val defaultLoadError = stringResource(R.string.web_load_error_detail)
  val app = context.applicationContext as RuntimeApplication
  val hostRouter = app.webHostRouter
  val notificationPermissionGate = remember { PermissionRequestGate() }
  val audioPermissionGate = remember { PermissionRequestGate() }

  val chooseFile = rememberLocalFileChooser()

  val notificationPermissionLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestPermission(),
  ) { granted -> notificationPermissionGate.complete(granted) }

  val audioPermissionLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestPermission(),
  ) { granted -> audioPermissionGate.complete(granted) }

  val hostBridge = remember(port, hostRouter, app) {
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
      initialUrl = url,
    )
  }

  val updateInterceptor = remember(port, app) {
    OpenChamberWebUpdateInterceptor(app.openChamberWebUpdateEndpoint(port))
  }

  val onRendererGone: (WebView) -> Unit = { deadView ->
    hostBridge.detachWebView(deadView)
    if (webView === deadView) webView = null
    (deadView.parent as? ViewGroup)?.removeView(deadView)
    deadView.destroy()
    loading = true
    hasLoadedOnce = false
    loadError = null
    loadedUrl = null
    webViewGeneration++
  }

  LaunchedEffect(active, webView) {
    val view = webView ?: return@LaunchedEffect
    if (active) {
      view.onResume()
      view.requestFocus()
    } else {
      view.onPause()
    }
  }

  BackHandler {
    val view = webView
    if (view != null && view.canGoBack()) {
      view.goBack()
    } else {
      onExit()
    }
  }

  DisposableEffect(Unit) {
    onDispose {
      notificationPermissionGate.clear()
      audioPermissionGate.clear()
      hostRouter.unbind(hostBridge)
      hostBridge.close()
      webView?.let { view ->
        view.stopLoading()
        view.destroy()
      }
    }
  }

  BoxWithConstraints(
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
              chromeClient = LocalWebChromeClient(
                context = viewContext,
                port = port,
                audioPermissionGate = audioPermissionGate,
                launchAudioPermission = { audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                chooseFile = chooseFile,
              ),
              defaultErrorDetail = defaultLoadError,
              onPageStarted = { _, isLocal ->
                if (isLocal) loading = true
              },
              onPageFinished = { pageUrl ->
                if ((pageUrl != null && WebNavigationPolicy.isLocalUrl(port, pageUrl)) || pageUrl == "about:blank") {
                  loading = false
                  hasLoadedOnce = true
                }
              },
              onLoadError = { detail ->
                loading = false
                loadError = detail
              },
              onUnauthorized = {
                loading = false
                onSessionExpired()
              },
              onRendererGone = onRendererGone,
              requestInterceptor = updateInterceptor::intercept,
            )
            hostRouter.bind(hostBridge)
            val loadTarget = if (webViewGeneration == 0) {
              url
            } else {
              app.webWindowStore.registry.snapshot(WebWindowRegistry.MAIN_WINDOW_ID)?.url
                ?.takeIf { WebNavigationPolicy.isLocalUrl(port, it) } ?: url
            }
            loadedUrl = url
            loadUrl(loadTarget)
          }.also { created ->
            webView = created
          }
        },
        update = { view ->
          if (loadedUrl != url) {
            loadedUrl = url
            loadError = null
            loading = true
            hasLoadedOnce = false
            view.loadUrl(url)
          }
        },
      )
    }

    if (loading && hasLoadedOnce) {
      LinearProgressIndicator(
        modifier = Modifier
          .fillMaxWidth()
          .height(3.dp)
          .align(Alignment.TopStart),
        color = colors.primary,
        trackColor = Color.Transparent,
      )
    }

    if (loadError == null && loading && !hasLoadedOnce) {
      Column(
        modifier = Modifier
          .fillMaxSize()
          .background(colors.background),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
      ) {
        CircularProgressIndicator(
          modifier = Modifier.size(28.dp),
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

    loadError?.let { errorDetail ->
      Column(
        modifier = Modifier
          .fillMaxSize()
          .background(colors.background)
          .verticalScroll(rememberScrollState())
          .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
      ) {
        Logo(size = 72.dp, contentDescription = null)
        Spacer(Modifier.height(20.dp))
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
        Spacer(Modifier.height(20.dp))
        PrimaryButton(
          text = stringResource(R.string.web_reload),
          onClick = {
            loadError = null
            loading = true
            hasLoadedOnce = false
            val view = webView
            if (view != null) view.reload() else loadedUrl = null
          },
        )
        Spacer(Modifier.height(10.dp))
        SecondaryButton(
          text = stringResource(R.string.web_quick_controls),
          onClick = onOpenControls,
        )
      }
    }

    val density = LocalDensity.current
    val maxDragPx = with(density) {
      ((maxHeight - 56.dp).coerceAtLeast(0.dp)).toPx() / 2f
    }
    var dragOffset by rememberSaveable { mutableFloatStateOf(0f) }
    LaunchedEffect(maxDragPx) {
      dragOffset = dragOffset.coerceIn(-maxDragPx, maxDragPx)
    }
    ControlsPill(
      maxDragPx = maxDragPx,
      onDrag = { delta ->
        dragOffset = (dragOffset + delta).coerceIn(-maxDragPx, maxDragPx)
      },
      onOpen = onOpenControls,
      modifier = Modifier
        .align(Alignment.CenterEnd)
        .offset { IntOffset(0, dragOffset.roundToInt()) },
    )
  }
}

@Composable
private fun ControlsPill(
  maxDragPx: Float,
  onDrag: (Float) -> Unit,
  onOpen: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val description = stringResource(R.string.web_pill_description)
  val runningState = stringResource(R.string.web_pill_state_running)
  val colors = OpenChamberPalette.current
  val shape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp)
  Box(
    modifier = modifier
      .width(48.dp)
      .height(60.dp)
      .clip(shape)
      .background(colors.elevated)
      .border(1.5.dp, colors.mutedForeground, shape)
      .pointerInput(maxDragPx) {
        if (maxDragPx <= 0f) return@pointerInput
        detectVerticalDragGestures { change, dragAmount ->
          change.consume()
          onDrag(dragAmount)
        }
      }
      .clickable(
        role = Role.Button,
        onClickLabel = description,
        onClick = onOpen,
      )
      .semantics {
        contentDescription = description
        stateDescription = runningState
      },
    contentAlignment = Alignment.Center,
  ) {
    Box(
      modifier = Modifier
        .size(12.dp)
        .background(colors.success, RoundedCornerShape(6.dp)),
    )
  }
}




@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickControlsSheet(
  state: EngineState.Ready,
  logs: List<LogLine>,
  onDismiss: () -> Unit,
  onRestart: () -> Unit,
  onOpenDesktopWindow: () -> Unit,
  onProjects: () -> Unit,
  onLogs: () -> Unit,
  onSettings: () -> Unit,
  onStop: () -> Unit,
) {
  val colors = OpenChamberPalette.current
  val context = LocalContext.current
  val clipboard = remember(context) {
    context.getSystemService(ClipboardManager::class.java)
  }
  var copied by rememberSaveable { mutableStateOf(false) }
  val url = "http://127.0.0.1:${state.port}"
  val copyLabel = stringResource(if (copied) R.string.quick_copied else R.string.quick_copy)

  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    shape = AppShapes.Sheet,
    containerColor = colors.background,
    contentColor = colors.foreground,
    contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    dragHandle = { BottomSheetDefaults.DragHandle(color = colors.mutedForeground) },
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .imePadding()
        .verticalScroll(rememberScrollState())
        .navigationBarsPadding()
        .padding(horizontal = 20.dp)
        .padding(bottom = 24.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      Text(
        text = stringResource(R.string.quick_title),
        style = MaterialTheme.typography.headlineSmall,
        color = colors.foreground,
      )
      StatusChip(
        label = stringResource(R.string.quick_status_running),
        dotColor = colors.success,
      )
      Surface(
        color = colors.subtle,
        shape = AppShapes.Card,
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Row(
          modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
          ) {
            Text(
              text = stringResource(R.string.quick_address),
              style = MaterialTheme.typography.bodySmall,
              color = colors.mutedForeground,
            )
            Text(
              text = url,
              fontFamily = JetBrainsMono,
              fontSize = 13.sp,
              lineHeight = 18.sp,
              color = colors.foreground,
            )
          }
          TextButton(
            onClick = {
              clipboard.setPrimaryClip(ClipData.newPlainText("Pocket Chamber URL", url))
              copied = true
            },
            modifier = Modifier.heightIn(min = Dimens.MinTouch),
            colors = ButtonDefaults.textButtonColors(contentColor = colors.primary),
          ) {
            Text(text = copyLabel, style = MaterialTheme.typography.labelMedium)
          }
        }
      }
      Surface(
        color = colors.elevated,
        shape = AppShapes.Card,
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column {
          QuickAction(
            label = stringResource(R.string.quick_restart),
            detail = stringResource(R.string.quick_restart_detail),
            onClick = onRestart,
          )
          DividerLine()
          QuickAction(
            label = stringResource(R.string.quick_desktop_window),
            detail = stringResource(R.string.quick_desktop_window_detail),
            onClick = onOpenDesktopWindow,
          )
          DividerLine()
          QuickAction(
            label = stringResource(R.string.quick_projects),
            detail = stringResource(R.string.quick_projects_detail),
            onClick = onProjects,
          )
          DividerLine()
          QuickAction(
            label = stringResource(R.string.quick_settings),
            detail = stringResource(R.string.quick_settings_detail),
            onClick = onSettings,
          )
          DividerLine()
          QuickAction(
            label = stringResource(R.string.quick_stop),
            detail = stringResource(R.string.quick_stop_detail),
            onClick = onStop,
            destructive = true,
          )
        }
      }
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Text(
          text = stringResource(R.string.quick_recent_logs),
          style = MaterialTheme.typography.titleSmall,
          color = colors.foreground,
          modifier = Modifier.weight(1f),
        )
        TextButton(
          onClick = onLogs,
          modifier = Modifier.heightIn(min = Dimens.MinTouch),
          colors = ButtonDefaults.textButtonColors(contentColor = colors.primary),
        ) {
          Text(
            text = stringResource(R.string.quick_all_logs),
            style = MaterialTheme.typography.labelMedium,
          )
        }
      }
      LogPanel(
        logs = logs.takeLast(4),
        emptyText = stringResource(R.string.quick_recent_empty),
        modifier = Modifier
          .fillMaxWidth()
          .height(132.dp),
      )
    }
  }
}

@Composable
private fun QuickAction(
  label: String,
  detail: String,
  onClick: () -> Unit,
  destructive: Boolean = false,
) {
  val colors = OpenChamberPalette.current
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(min = 64.dp)
      .clickable(
        role = Role.Button,
        onClickLabel = label,
        onClick = onClick,
      )
      .padding(horizontal = 18.dp, vertical = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(
      modifier = Modifier.fillMaxWidth(),
      verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      Text(
        text = label,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = if (destructive) colors.error else colors.foreground,
      )
      Text(
        text = detail,
        style = MaterialTheme.typography.bodySmall,
        color = colors.mutedForeground,
      )
    }
  }
}
