package me.yoganata.pocketchamber.runtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import me.yoganata.pocketchamber.MainActivity
import me.yoganata.pocketchamber.R

class ServerNotifications(private val context: Context) {
  fun createChannel() {
    val manager = context.getSystemService(NotificationManager::class.java)
    val channel = NotificationChannel(CHANNEL_ID, "Server status", NotificationManager.IMPORTANCE_LOW).apply {
      description = "Ongoing local server status and controls."
      setShowBadge(false)
      lockscreenVisibility = Notification.VISIBILITY_PUBLIC
    }
    manager.createNotificationChannel(channel)
  }

  fun buildForState(state: EngineState): Notification {
    val title: String
    val text: String
    when (state) {
      is EngineState.Installing -> {
        val updating = state.detail.contains("OpenChamber") && state.detail != "Checking installed runtime"
        title = if (updating) "Updating OpenChamber" else "Setting up runtime"
        text = when {
          updating -> state.percent?.let { "Updating OpenChamber · $it%" } ?: "Updating OpenChamber…"
          else -> state.percent?.let { "Installing runtime · $it%" } ?: "Installing runtime…"
        }
      }
      is EngineState.StartingServer, is EngineState.Stopped, is EngineState.Error, is EngineState.NotInstalled -> {
        title = "Starting server"
        text = "Preparing local server…"
      }
      is EngineState.Connecting -> {
        title = "Starting server"
        text = "Waiting for health check · attempt ${state.attempt}"
      }
      is EngineState.Ready -> {
        title = "Server running"
        text = "127.0.0.1:${state.port}"
      }
    }
    return build(title, text)
  }

  fun buildStopping(): Notification = build("Stopping server", "Shutting down local server…")

  private fun build(title: String, text: String): Notification {
    val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    val openIntent = PendingIntent.getActivity(
      context,
      1,
      Intent(context, MainActivity::class.java).apply {
        action = Intent.ACTION_MAIN
        addCategory(Intent.CATEGORY_LAUNCHER)
        this.flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
      },
      pendingFlags,
    )
    val stopIntent = PendingIntent.getForegroundService(
      context,
      2,
      Intent(context, ServerService::class.java).setAction(ServerService.ACTION_STOP),
      pendingFlags,
    )
    return NotificationCompat.Builder(context, CHANNEL_ID)
      .setSmallIcon(R.drawable.ic_stat_terminal)
      .setColor(0xFFB35017.toInt())
      .setContentTitle(title)
      .setContentText(text)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setShowWhen(false)
      .setCategory(NotificationCompat.CATEGORY_SERVICE)
      .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
      .setPriority(NotificationCompat.PRIORITY_LOW)
      .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
      .setContentIntent(openIntent)
      .addAction(R.drawable.ic_action_open, "Open", openIntent)
      .addAction(R.drawable.ic_action_stop, "Stop Server", stopIntent)
      .build()
  }

  companion object {
    const val CHANNEL_ID = "server_status"
  }
}
