package me.yoganata.pocketchamber.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebHostRouterTest {
  private class FakeBridge : HostBridgeTarget {
    val clicks = mutableListOf<WebNotificationClick>()
    var syncs = 0

    override fun dispatchNotificationClick(click: WebNotificationClick) {
      clicks.add(click)
    }

    override fun syncNotificationPermission() {
      syncs++
    }
  }

  @Test
  fun pendingClicksWaitForBridgeAndFlushInOrder() {
    val router = WebHostRouter()
    val first = WebNotificationClick("one", "/?session=one")
    val second = WebNotificationClick("two", null)

    router.openNotification(first)
    router.openNotification(second)

    val bridge = FakeBridge()
    router.bind(bridge)

    assertEquals(listOf(first, second), bridge.clicks)
    router.openNotification(second)
    assertEquals(listOf(first, second, second), bridge.clicks)
  }

  @Test
  fun pendingClicksKeepMostRecentBoundedWindow() {
    val router = WebHostRouter()
    repeat(12) { index -> router.openNotification(WebNotificationClick("id-$index", null)) }

    val bridge = FakeBridge()
    router.bind(bridge)

    assertEquals((4..11).map { index -> "id-$index" }, bridge.clicks.map { it.id })
  }

  @Test
  fun unbindOnlyClearsMatchingBridge() {
    val router = WebHostRouter()
    val first = FakeBridge()
    val second = FakeBridge()
    router.bind(first)
    router.bind(second)
    router.unbind(first)
    router.onHostResumed()
    assertEquals(1, second.syncs)
    assertEquals(0, first.syncs)

    router.openNotification(WebNotificationClick("after-unbind", null))
    assertEquals(1, second.clicks.size)
    assertTrue(first.clicks.isEmpty())

    router.unbind(second)
    router.openNotification(WebNotificationClick("queued", null))
    val third = FakeBridge()
    router.bind(third)
    assertEquals(listOf("queued"), third.clicks.map { it.id })
  }
}
