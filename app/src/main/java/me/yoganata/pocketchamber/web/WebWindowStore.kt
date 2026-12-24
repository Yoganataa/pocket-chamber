package me.yoganata.pocketchamber.web

import android.app.Activity
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.util.Log
import java.lang.ref.WeakReference
import java.util.UUID
import me.yoganata.pocketchamber.MainActivity

class WebWindowStore(context: Context) {
  private val appContext = context.applicationContext
  @Volatile
  private var localPort: Int? = null
  private val launcher = AndroidWebWindowLauncher(appContext) { localPort }
  val registry: WebWindowRegistry = WebWindowRegistry(launcher)

  fun notePort(port: Int) {
    if (port in 1..65535) localPort = port
  }

  fun attachMainActivity(activity: MainActivity) {
    launcher.attachMain(activity)
  }

  fun detachMainActivity(activity: MainActivity) {
    launcher.detachMain(activity)
  }

  fun consumeAbortedCreate(windowId: String): Boolean = launcher.consumeClosedBeforeCreate(windowId)

  fun registerActivity(activity: WebWindowActivity, windowId: String): WindowSnapshot {
    val snapshot = registry.snapshot(windowId)?.takeIf { it.alive }
      ?: throw WebWindowException("InvalidStateError", "The window is no longer open.")
    launcher.attach(windowId, activity)
    return snapshot
  }

  fun onActivityDestroyed(activity: WebWindowActivity, windowId: String, changingConfigurations: Boolean) {
    launcher.detach(windowId, activity)
    if (!changingConfigurations) registry.closeWindow(windowId)
  }

  fun openFromHost(port: Int, url: String, name: String): WindowSnapshot {
    notePort(port)
    val normalized = WebNavigationPolicy.normalizeWindowUrl(port, url)
      ?: throw WebWindowException("SecurityError", "Window URL must stay on the local origin.")
    val existing = registry.children(WebWindowRegistry.MAIN_WINDOW_ID)
      .firstOrNull { snapshot -> snapshot.alive && snapshot.name == name }
    if (existing != null) {
      return registry.reuse(
        requesterId = WebWindowRegistry.MAIN_WINDOW_ID,
        targetId = existing.id,
        name = name,
        url = normalized.takeIf { it != existing.url },
      )
    }
    val windowId = "w-" + UUID.randomUUID().toString()
    return registry.open(
      requesterId = WebWindowRegistry.MAIN_WINDOW_ID,
      windowId = windowId,
      name = name,
      url = normalized,
    )
  }

  fun openDesktopWindow(port: Int): Boolean =
    try {
      openFromHost(port, "${WebFilePolicy.localOrigin(port)}/?surface=desktop", DESKTOP_WINDOW_NAME)
      true
    } catch (error: WebWindowException) {
      Log.w(TAG, "Unable to open the desktop window.", error)
      false
    }

  companion object {
    const val DESKTOP_WINDOW_NAME = "desktop-window"
    private const val TAG = "WebWindowStore"
  }
}

private class AndroidWebWindowLauncher(
  private val appContext: Context,
  private val portProvider: () -> Int?,
) : WindowLauncher {
  private var mainActivity = WeakReference<MainActivity>(null)
  private val activities = mutableMapOf<String, WeakReference<WebWindowActivity>>()
  private val closedBeforeCreate = LinkedHashSet<String>()

  fun attachMain(activity: MainActivity) {
    mainActivity = WeakReference(activity)
  }

  fun detachMain(activity: MainActivity) {
    if (mainActivity.get() === activity) mainActivity = WeakReference(null)
  }

  fun attach(windowId: String, activity: WebWindowActivity) {
    activities[windowId] = WeakReference(activity)
  }

  fun detach(windowId: String, activity: WebWindowActivity) {
    if (activities[windowId]?.get() === activity) activities.remove(windowId)
  }

  fun consumeClosedBeforeCreate(windowId: String): Boolean = synchronized(closedBeforeCreate) {
    closedBeforeCreate.remove(windowId)
  }

  override fun launch(window: WindowSnapshot) {
    val port = portProvider() ?: WebNavigationPolicy.localPort(window.url)
      ?: throw WebWindowException("NotSupportedError", "No local port is available for the new window.")
    val intent = WebWindowActivity.createOpenIntent(appContext, window, port)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
    try {
      appContext.startActivity(intent)
    } catch (error: ActivityNotFoundException) {
      throw WebWindowException("NotSupportedError", "No activity can open a new window.")
    } catch (error: SecurityException) {
      throw WebWindowException("NotAllowedError", "The system denied opening a new window.")
    }
  }

  override fun bringToFront(windowId: String) {
    val target: Activity? = if (windowId == WebWindowRegistry.MAIN_WINDOW_ID) {
      mainActivity.get()
    } else {
      activities[windowId]?.get()
    }
    if (target == null || target.isFinishing) return
    try {
      val manager = appContext.getSystemService(ActivityManager::class.java) ?: return
      manager.moveTaskToFront(target.taskId, 0)
    } catch (error: Exception) {
      Log.w(TAG, "Unable to focus window $windowId.", error)
    }
  }

  override fun navigate(windowId: String, url: String) {
    activities[windowId]?.get()?.loadWindowUrl(url)
  }

  override fun close(windowId: String) {
    val activity = activities.remove(windowId)?.get()
    if (activity != null) {
      if (Looper.myLooper() == Looper.getMainLooper()) {
        activity.finish()
      } else {
        activity.runOnUiThread { activity.finish() }
      }
      return
    }
    synchronized(closedBeforeCreate) {
      closedBeforeCreate.add(windowId)
      while (closedBeforeCreate.size > MAX_CANCELLED_WINDOWS) {
        closedBeforeCreate.remove(closedBeforeCreate.first())
      }
    }
  }

  companion object {
    private const val TAG = "WebWindowLauncher"
    private const val MAX_CANCELLED_WINDOWS = 32
  }
}
