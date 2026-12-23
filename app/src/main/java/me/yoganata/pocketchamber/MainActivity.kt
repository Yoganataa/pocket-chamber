package me.yoganata.pocketchamber

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import me.yoganata.pocketchamber.ui.engine.EngineScreen
import me.yoganata.pocketchamber.ui.engine.EngineViewModel
import me.yoganata.pocketchamber.ui.theme.OpenChamberTheme

class MainActivity : ComponentActivity() {
  private val notificationPermissionLauncher =
    registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
    )
    if (
      Build.VERSION.SDK_INT >= 33 &&
      ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) {
      notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    setContent {
      OpenChamberTheme {
        val viewModel: EngineViewModel = viewModel()
        val state by viewModel.state.collectAsStateWithLifecycle()
        val logs by viewModel.logs.collectAsStateWithLifecycle()
        val keepCpuAwake by viewModel.keepCpuAwake.collectAsStateWithLifecycle()
        EngineScreen(
          state = state,
          logs = logs,
          keepCpuAwake = keepCpuAwake,
          onStart = viewModel::start,
          onStop = viewModel::stop,
          onReinstall = viewModel::reinstall,
          onInstallCustomRuntime = viewModel::installCustomRuntime,
          onKeepCpuAwakeChange = viewModel::setKeepCpuAwake,
        )
      }
    }
  }
}
