package me.yoganata.pocketchamber.web

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import me.yoganata.pocketchamber.MainActivity
import me.yoganata.pocketchamber.R

data class WebNotificationClick(val id: String, val url: String?)

class WebNotificationCenter(context: Context) {
  private val appContext = context.applicationContext
  private val manager = appContext.getSystemService(NotificationManager::class.java)
  private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  private data class Entry(val androidId: Int, val tag: String)

  private val entries = mutableMapOf<String, Entry>()
  private val notificationIdByTag = mutableMapOf<String, String>()
  private var nextAndroidId = FIRST_ANDROID_ID

  init {
    ensureChannel()
  }

  fun ensureChannel() {
    val channel = NotificationChannel(
      CHANNEL_ID,
      appContext.getString(R.string.web_notification_channel_name),
      NotificationManager.IMPORTANCE_HIGH,
    ).apply {
      description = appContext.getString(R.string.web_notification_channel_description)
      lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
    }
    manager.createNotificationChannel(channel)
  }

  fun areNotificationsAllowed(): Boolean =
    NotificationManagerCompat.from(appContext).areNotificationsEnabled()

  fun canPostNotifications(): Boolean {
    if (
      Build.VERSION.SDK_INT >= 33 &&
      ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) {
      return false
    }
    return areNotificationsAllowed()
  }

  fun initialPermission(): String {
    if (!prefs.getBoolean(KEY_PERMISSION_REQUESTED, false)) return "default"
    return if (canPostNotifications()) "granted" else "denied"
  }

  fun recordPermissionRequest(granted: Boolean): String {
    prefs.edit().putBoolean(KEY_PERMISSION_REQUESTED, true).apply()
    return if (granted && canPostNotifications()) "granted" else "denied"
  }

  @Synchronized
  fun show(
    id: String,
    title: String,
    body: String,
    tag: String,
    silent: Boolean,
    url: String?,
  ): Boolean {
    if (id.isBlank() || !canPostNotifications()) return false

    if (tag.isNotEmpty()) {
      notificationIdByTag[tag]?.let { previousId -> cancelInternal(previousId) }
    }
    cancelInternal(id)

    val androidId = nextAndroidId++
    val notification = buildNotification(androidId, id, title, body, silent, url)
    return try {
      manager.notify(androidId, notification)
      entries[id] = Entry(androidId, tag)
      if (tag.isNotEmpty()) notificationIdByTag[tag] = id
      true
    } catch (error: SecurityException) {
      false
    }
  }

  @Synchronized
  fun close(id: String): Boolean {
    val existed = entries.containsKey(id)
    cancelInternal(id)
    return existed
  }

  @Synchronized
  fun closeByTag(tag: String): Boolean {
    if (tag.isEmpty()) return false
    val id = notificationIdByTag[tag] ?: return false
    cancelInternal(id)
    return true
  }

  private fun cancelInternal(id: String) {
    val entry = entries.remove(id) ?: return
    if (entry.tag.isNotEmpty() && notificationIdByTag[entry.tag] == id) {
      notificationIdByTag.remove(entry.tag)
    }
    manager.cancel(entry.androidId)
  }

  private fun buildNotification(
    androidId: Int,
    jsId: String,
    title: String,
    body: String,
    silent: Boolean,
    url: String?,
  ): android.app.Notification {
    val intent = Intent(appContext, MainActivity::class.java).apply {
      action = ACTION_OPEN_WEB_NOTIFICATION
      flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
      putExtra(EXTRA_CLICK_ID, jsId)
      if (!url.isNullOrBlank()) putExtra(EXTRA_CLICK_URL, url)
    }
    val pendingIntent = PendingIntent.getActivity(
      appContext,
      androidId,
      intent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    val builder = NotificationCompat.Builder(appContext, CHANNEL_ID)
      .setSmallIcon(R.drawable.ic_stat_terminal)
      .setColor(0xFFB35017.toInt())
      .setContentTitle(title.ifBlank { appContext.getString(R.string.web_notification_default_title) })
      .setContentText(body)
      .setStyle(NotificationCompat.BigTextStyle().bigText(body))
      .setAutoCancel(true)
      .setShowWhen(true)
      .setWhen(System.currentTimeMillis())
      .setPriority(NotificationCompat.PRIORITY_HIGH)
      .setCategory(NotificationCompat.CATEGORY_MESSAGE)
      .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
      .setContentIntent(pendingIntent)
    if (silent) builder.setSilent(true)
    return builder.build()
  }

  companion object {
    const val CHANNEL_ID = "openchamber_alerts"
    const val ACTION_OPEN_WEB_NOTIFICATION = "me.yoganata.pocketchamber.action.OPEN_WEB_NOTIFICATION"
    const val EXTRA_CLICK_ID = "me.yoganata.pocketchamber.extra.WEB_NOTIFICATION_CLICK_ID"
    const val EXTRA_CLICK_URL = "me.yoganata.pocketchamber.extra.WEB_NOTIFICATION_CLICK_URL"
    private const val PREFS_NAME = "web_host_preferences"
    private const val KEY_PERMISSION_REQUESTED = "notification_permission_requested"
    private const val FIRST_ANDROID_ID = 5100
  }
}
