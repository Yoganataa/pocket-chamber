package me.yoganata.pocketchamber

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import me.yoganata.pocketchamber.ui.app.AppRoot
import me.yoganata.pocketchamber.ui.theme.OpenChamberTheme
import me.yoganata.pocketchamber.web.WebNotificationCenter
import me.yoganata.pocketchamber.web.WebNotificationClick

class MainActivity : ComponentActivity() {
  private val app: RuntimeApplication
    get() = application as RuntimeApplication

  private val notificationPermissionLauncher =
    registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    app.webWindowStore.attachMainActivity(this)
    consumeWebNotification(intent)
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
    )
    if (
      Build.VERSION.SDK_INT >= 33 &&
      ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) {
      notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    setContent {
      OpenChamberTheme {
        AppRoot()
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    consumeWebNotification(intent)
  }

  override fun onResume() {
    super.onResume()
    app.webHostRouter.onHostResumed()
  }

  override fun onDestroy() {
    app.webWindowStore.detachMainActivity(this)
    super.onDestroy()
  }

  private fun consumeWebNotification(intent: Intent?) {
    if (intent?.action != WebNotificationCenter.ACTION_OPEN_WEB_NOTIFICATION) return
    val id = intent.getStringExtra(WebNotificationCenter.EXTRA_CLICK_ID).orEmpty()
    val url = intent.getStringExtra(WebNotificationCenter.EXTRA_CLICK_URL)
    intent.action = null
    intent.removeExtra(WebNotificationCenter.EXTRA_CLICK_ID)
    intent.removeExtra(WebNotificationCenter.EXTRA_CLICK_URL)
    if (id.isBlank()) return
    app.webHostRouter.openNotification(WebNotificationClick(id, url))
  }
}
