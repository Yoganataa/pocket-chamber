package me.yoganata.pocketchamber.runtime

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import me.yoganata.pocketchamber.RuntimeApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps the local server alive with a foreground notification and a partial wake lock.
 * The wake lock and notification exist only while the engine is installing/starting/running.
 */
class ServerService : Service() {
  private val app: RuntimeApplication by lazy { application as RuntimeApplication }
  private val engine: ServerEngine by lazy { app.engine }
  private val preferences: EnginePreferences by lazy { app.preferences }
  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val notifications by lazy { ServerNotifications(this) }
  private val prefs by lazy { getSharedPreferences(SERVICE_PREFS, Context.MODE_PRIVATE) }
  private var wakeLock: PowerManager.WakeLock? = null
  private var active = false
  private var finishing = false
  private var foregroundStarted = false

  override fun onCreate() {
    super.onCreate()
    notifications.createChannel()
    wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
      .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
      .apply { setReferenceCounted(false) }
    serviceScope.launch {
      engine.state.collect { state ->
        if (!active) return@collect
        if (state.isActiveWork()) {
          if (foregroundStarted) {
            updateNotification(notifications.buildForState(state))
          }
        } else {
          finishRun()
        }
      }
    }
    serviceScope.launch {
      preferences.keepCpuAwake.collect { enabled ->
        if (!active) return@collect
        if (enabled) acquireWakeLock() else releaseWakeLock()
      }
    }
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      null -> {
        if (!prefs.getBoolean(KEY_SHOULD_RUN, false)) {
          stopSelf()
          return START_NOT_STICKY
        }
        beginStart(reinstall = false)
      }
      ACTION_START -> beginStart(reinstall = false)
      ACTION_RESTART -> beginWork { engine.restart() }
      ACTION_REINSTALL -> beginStart(reinstall = true)
      ACTION_INSTALL_CUSTOM -> {
        val url = intent.getStringExtra(EXTRA_CUSTOM_URL)
        val sha256 = intent.getStringExtra(EXTRA_CUSTOM_SHA256)
        if (url == null || sha256 == null) {
          Log.w(LOG_TAG, "Ignoring custom runtime install without URL and SHA-256")
          finishRun()
          return START_NOT_STICKY
        }
        beginCustomInstall(url, sha256)
      }
      ACTION_UPDATE_OPENCHAMBER -> {
        val version = intent.getStringExtra(EXTRA_UPDATE_VERSION)
        if (version.isNullOrBlank()) {
          Log.w(LOG_TAG, "Ignoring OpenChamber update without a target version")
          finishRun()
          return START_NOT_STICKY
        }
        beginOpenChamberUpdate(version)
      }
      ACTION_SWITCH_OPENCHAMBER -> {
        val version = intent.getStringExtra(EXTRA_UPDATE_VERSION)
        if (version.isNullOrBlank()) {
          Log.w(LOG_TAG, "Ignoring OpenChamber switch without a target version")
          finishRun()
          return START_NOT_STICKY
        }
        val rollback = intent.getBooleanExtra(EXTRA_ROLLBACK, false)
        beginWork { engine.switchOpenChamber(version, rollback) }
      }
      ACTION_STOP -> beginStop()
      else -> {
        Log.w(LOG_TAG, "Ignoring unknown service action: ${intent.action}")
        finishRun()
        return START_NOT_STICKY
      }
    }
    return START_STICKY
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onDestroy() {
    serviceScope.cancel()
    if (active && engine.state.value.isActiveWork()) {
      engine.stop()
    }
    active = false
    releaseWakeLock()
    foregroundStarted = false
    super.onDestroy()
  }

  private fun beginStart(reinstall: Boolean) {
    beginWork {
      if (reinstall) engine.reinstall() else engine.start()
    }
  }

  private fun beginCustomInstall(url: String, sha256: String) {
    beginWork {
      engine.installCustomRuntime(url, sha256)
    }
  }

  private fun beginOpenChamberUpdate(version: String) {
    beginWork {
      engine.updateOpenChamber(version)
    }
  }

  private fun beginWork(action: () -> Unit) {
    finishing = false
    active = true
    prefs.edit().putBoolean(KEY_SHOULD_RUN, true).apply()
    if (preferences.keepCpuAwake.value) acquireWakeLock() else releaseWakeLock()
    val current = engine.state.value
    ensureForeground(
      if (current.isActiveWork()) notifications.buildForState(current) else notifications.buildForState(EngineState.StartingServer),
    )
    action()
  }

  private fun beginStop() {
    finishing = false
    active = true
    prefs.edit().putBoolean(KEY_SHOULD_RUN, false).apply()
    ensureForeground(notifications.buildStopping())
    releaseWakeLock()
    engine.stop()
    if (!engine.state.value.isActiveWork()) {
      finishRun()
    }
  }

  private fun ensureForeground(notification: Notification) {
    val type = when {
      Build.VERSION.SDK_INT >= 34 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
      Build.VERSION.SDK_INT >= 29 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
      else -> 0
    }
    ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    foregroundStarted = true
  }

  @SuppressLint("MissingPermission")
  private fun updateNotification(notification: Notification) {
    if (
      Build.VERSION.SDK_INT >= 33 &&
      checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) {
      return
    }
    NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification)
  }

  private fun finishRun() {
    if (finishing) return
    finishing = true
    active = false
    prefs.edit().putBoolean(KEY_SHOULD_RUN, false).apply()
    if (foregroundStarted) {
      ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
      foregroundStarted = false
    }
    releaseWakeLock()
    stopSelf()
  }

  private fun acquireWakeLock() {
    val lock = wakeLock ?: return
    if (!lock.isHeld) lock.acquire()
  }

  private fun releaseWakeLock() {
    val lock = wakeLock ?: return
    if (lock.isHeld) lock.release()
  }

  companion object {
    const val ACTION_START = "me.yoganata.pocketchamber.runtime.action.START"
    const val ACTION_STOP = "me.yoganata.pocketchamber.runtime.action.STOP"
    const val ACTION_RESTART = "me.yoganata.pocketchamber.runtime.action.RESTART"
    const val ACTION_REINSTALL = "me.yoganata.pocketchamber.runtime.action.REINSTALL"
    const val ACTION_INSTALL_CUSTOM = "me.yoganata.pocketchamber.runtime.action.INSTALL_CUSTOM"
    const val ACTION_UPDATE_OPENCHAMBER = "me.yoganata.pocketchamber.runtime.action.UPDATE_OPENCHAMBER"
    const val ACTION_SWITCH_OPENCHAMBER = "me.yoganata.pocketchamber.runtime.action.SWITCH_OPENCHAMBER"
    const val EXTRA_CUSTOM_URL = "me.yoganata.pocketchamber.runtime.extra.CUSTOM_URL"
    const val EXTRA_CUSTOM_SHA256 = "me.yoganata.pocketchamber.runtime.extra.CUSTOM_SHA256"
    const val EXTRA_UPDATE_VERSION = "me.yoganata.pocketchamber.runtime.extra.UPDATE_VERSION"
    const val EXTRA_ROLLBACK = "me.yoganata.pocketchamber.runtime.extra.ROLLBACK"
    private const val LOG_TAG = "RuntimeService"
    private const val SERVICE_PREFS = "server_service"
    private const val KEY_SHOULD_RUN = "should_run"
    private const val NOTIFICATION_ID = 3100
    private const val WAKE_LOCK_TAG = "runtime:server"

    fun start(context: Context) {
      val intent = Intent(context, ServerService::class.java).setAction(ACTION_START)
      ContextCompat.startForegroundService(context, intent)
    }

    fun stop(context: Context) {
      val intent = Intent(context, ServerService::class.java).setAction(ACTION_STOP)
      ContextCompat.startForegroundService(context, intent)
    }

    fun restart(context: Context) {
      val intent = Intent(context, ServerService::class.java).setAction(ACTION_RESTART)
      ContextCompat.startForegroundService(context, intent)
    }

    fun reinstall(context: Context) {
      val intent = Intent(context, ServerService::class.java).setAction(ACTION_REINSTALL)
      ContextCompat.startForegroundService(context, intent)
    }

    fun installCustomRuntime(context: Context, url: String, sha256: String) {
      val intent = Intent(context, ServerService::class.java)
        .setAction(ACTION_INSTALL_CUSTOM)
        .putExtra(EXTRA_CUSTOM_URL, url)
        .putExtra(EXTRA_CUSTOM_SHA256, sha256)
      ContextCompat.startForegroundService(context, intent)
    }

    fun updateOpenChamber(context: Context, version: String) {
      val intent = Intent(context, ServerService::class.java)
        .setAction(ACTION_UPDATE_OPENCHAMBER)
        .putExtra(EXTRA_UPDATE_VERSION, version)
      ContextCompat.startForegroundService(context, intent)
    }

    fun switchOpenChamber(context: Context, version: String, rollback: Boolean = false) {
      val intent = Intent(context, ServerService::class.java)
        .setAction(ACTION_SWITCH_OPENCHAMBER)
        .putExtra(EXTRA_UPDATE_VERSION, version)
        .putExtra(EXTRA_ROLLBACK, rollback)
      ContextCompat.startForegroundService(context, intent)
    }
  }
}
