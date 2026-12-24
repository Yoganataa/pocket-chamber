package me.yoganata.pocketchamber.web

interface HostBridgeTarget {
  fun dispatchNotificationClick(click: WebNotificationClick)
  fun syncNotificationPermission()
}

/**
 * Routes native notification taps to the currently mounted local WebView bridge, keeping the most
 * recent taps until a bridge is ready (for example while the WebView signs in after a cold start).
 */
class WebHostRouter {
  private val pending = ArrayDeque<WebNotificationClick>()
  private var bridge: HostBridgeTarget? = null

  @Synchronized
  fun bind(bridge: HostBridgeTarget) {
    this.bridge = bridge
    while (pending.isNotEmpty()) {
      bridge.dispatchNotificationClick(pending.removeFirst())
    }
  }

  @Synchronized
  fun unbind(bridge: HostBridgeTarget) {
    if (this.bridge === bridge) {
      this.bridge = null
    }
  }

  @Synchronized
  fun openNotification(click: WebNotificationClick) {
    val active = bridge
    if (active != null) {
      active.dispatchNotificationClick(click)
      return
    }
    pending.addLast(click)
    while (pending.size > MAX_PENDING_CLICKS) {
      pending.removeFirst()
    }
  }

  @Synchronized
  fun onHostResumed() {
    bridge?.syncNotificationPermission()
  }

  companion object {
    private const val MAX_PENDING_CLICKS = 8
  }
}
