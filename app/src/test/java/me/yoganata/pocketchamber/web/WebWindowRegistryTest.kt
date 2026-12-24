package me.yoganata.pocketchamber.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class WebWindowRegistryTest {
  private class FakeLauncher : WindowLauncher {
    val launched = mutableListOf<WindowSnapshot>()
    val focused = mutableListOf<String>()
    val navigated = mutableListOf<Pair<String, String>>()
    val closed = mutableListOf<String>()

    override fun launch(window: WindowSnapshot) {
      launched.add(window)
    }

    override fun bringToFront(windowId: String) {
      focused.add(windowId)
    }

    override fun navigate(windowId: String, url: String) {
      navigated.add(windowId to url)
    }

    override fun close(windowId: String) {
      closed.add(windowId)
    }
  }

  private class FakeListener : WindowListener {
    val events = mutableListOf<Pair<String, WindowSnapshot>>()

    override fun onWindowEvent(event: String, window: WindowSnapshot) {
      events.add(event to window)
    }
  }

  private fun local(url: String) = "http://127.0.0.1:3100$url"

  @Test
  fun openTracksOwnerNameUrlAndNotifiesListener() {
    val launcher = FakeLauncher()
    val registry = WebWindowRegistry(launcher)
    val main = FakeListener()
    registry.registerMain(main, local("/"))

    val popup = registry.open("main", "w-1", "context-window", local("/?contextWindow=owner&surface=desktop"))

    assertEquals(WindowSnapshot("w-1", "context-window", local("/?contextWindow=owner&surface=desktop"), "main", true), popup)
    assertEquals(listOf(popup), launcher.launched)
    assertEquals(listOf("window.opened" to popup), main.events)
    assertEquals(registry.snapshot("main"), registry.opener("w-1"))
    assertEquals(listOf(popup), registry.children("main"))
  }

  @Test
  fun openRejectsInvalidIdsUrlsAndMissingRequester() {
    val registry = WebWindowRegistry(FakeLauncher())
    registry.registerMain(FakeListener(), local("/"))

    expectWindowError("TypeError") { registry.open("main", "bad id", "popup", local("/")) }
    expectWindowError("TypeError") { registry.open("main", "", "popup", local("/")) }
    expectWindowError("InvalidStateError") { registry.open("main", "main", "popup", local("/")) }
    expectWindowError("SecurityError") { registry.open("main", "w-1", "popup", "https://example.com/") }
    expectWindowError("InvalidStateError") { registry.open("missing", "w-3", "popup", local("/")) }
    assertNull(registry.snapshot("w-1"))
  }

  @Test
  fun reuseNavigatesNamedWindowAndForbidsForeignOwners() {
    val launcher = FakeLauncher()
    val registry = WebWindowRegistry(launcher)
    val main = FakeListener()
    val first = FakeListener()
    registry.registerMain(main, local("/"))
    val popup = registry.open("main", "w-1", "first", local("/a"))
    registry.bindListener(popup.id, first)
    val second = registry.open("main", "w-2", "second", local("/b"))
    registry.bindListener(second.id, FakeListener())

    val reused = registry.reuse(
      requesterId = "main",
      targetId = "w-1",
      name = "renamed",
      url = local("/c"),
    )

    assertEquals("renamed", reused.name)
    assertEquals(local("/c"), reused.url)
    assertEquals(listOf("w-1" to local("/c")), launcher.navigated)
    assertEquals(listOf("w-1"), launcher.focused)
    assertEquals(listOf("window.location" to reused), main.events.filter { it.first == "window.location" })
    assertTrue(first.events.isEmpty())

    expectWindowError("NotAllowedError") {
      registry.reuse("w-2", "w-1", "stolen", local("/d"))
    }
    expectWindowError("SecurityError") {
      registry.reuse("main", "w-1", "renamed", "https://example.com/")
    }
    expectWindowError("InvalidStateError") {
      registry.reuse("main", "missing", null, local("/"))
    }
  }

  @Test
  fun focusAndCloseRespectOpenerRelationships() {
    val launcher = FakeLauncher()
    val registry = WebWindowRegistry(launcher)
    val main = FakeListener()
    val first = FakeListener()
    val second = FakeListener()
    registry.registerMain(main, local("/"))
    val one = registry.open("main", "w-1", "one", local("/a"))
    val two = registry.open("main", "w-2", "two", local("/b"))
    registry.bindListener(one.id, first)
    registry.bindListener(two.id, second)

    registry.focusByRequest("w-1", "main")
    registry.focusByRequest("main", "w-1")
    registry.focusByRequest("w-1", "w-1")
    assertEquals(listOf("main", "w-1", "w-1"), launcher.focused)
    expectWindowError("NotAllowedError") { registry.focusByRequest("w-1", "w-2") }

    expectWindowError("NotAllowedError") { registry.closeByRequest("w-1", "w-2") }
    assertTrue(registry.isAlive("w-2"))
    registry.closeByRequest("main", "w-2")
    assertEquals(listOf("w-2"), launcher.closed)

    registry.closeByRequest("main", "w-1")
    assertFalse(registry.isAlive("w-1"))
    assertTrue(main.events.any { it.first == "window.closed" && it.second.id == "w-1" })
    assertEquals(listOf("w-2", "w-1"), launcher.closed)
  }

  @Test
  fun closingOwnerClosesChildrenRecursively() {
    val launcher = FakeLauncher()
    val registry = WebWindowRegistry(launcher)
    val main = FakeListener()
    val grandchild = FakeListener()
    registry.registerMain(main, local("/"))
    registry.open("main", "w-1", "one", local("/a"))
    registry.open("w-1", "w-2", "two", local("/b"))
    registry.bindListener("w-2", grandchild)

    registry.closeWindow("w-1")

    assertFalse(registry.isAlive("w-1"))
    assertFalse(registry.isAlive("w-2"))
    assertEquals(setOf("w-1", "w-2"), launcher.closed.toSet())
    assertTrue(grandchild.events.any { it.first == "window.closed" && it.second.id == "w-1" })
    assertTrue(main.events.any { it.first == "window.closed" && it.second.id == "w-1" })
    assertEquals(emptyList<WindowSnapshot>(), registry.children("w-1"))

    registry.open("main", "w-3", "three", local("/c"))
    registry.closeWindow("main")
    assertFalse(registry.isAlive("main"))
    assertFalse(registry.isAlive("w-3"))
    assertTrue(launcher.closed.contains("w-3"))
    assertFalse(launcher.closed.contains("main"))
  }

  @Test
  fun openHonorsQuotaAndValidatesNames() {
    val registry = WebWindowRegistry(FakeLauncher(), maxPopupWindows = 2)
    registry.registerMain(FakeListener(), local("/"))
    registry.open("main", "w-1", "   ", local("/a"))
    registry.open("main", "w-2", "two", local("/b"))
    assertEquals("_blank", registry.snapshot("w-1")?.name)
    expectWindowError("QuotaExceededError") { registry.open("main", "w-3", "three", local("/c")) }
    registry.closeWindow("w-2")
    expectWindowError("TypeError") { registry.open("main", "w-3", "bad\nname", local("/c")) }
    expectWindowError("TypeError") { registry.open("main", "w-3", "x".repeat(129), local("/c")) }
    registry.open("main", "w-3", "three", local("/c"))
    assertEquals(true, registry.isAlive("w-3"))
  }

  @Test
  fun locationUpdatesGoToParentAndChildrenOnly() {
    val registry = WebWindowRegistry(FakeLauncher())
    val main = FakeListener()
    val first = FakeListener()
    val sibling = FakeListener()
    registry.registerMain(main, local("/"))
    val one = registry.open("main", "w-1", "one", local("/a"))
    val two = registry.open("main", "w-2", "two", local("/b"))
    registry.bindListener(one.id, first)
    registry.bindListener(two.id, sibling)
    val child = registry.open("w-1", "w-3", "child", local("/c"))
    val childListener = FakeListener()
    registry.bindListener(child.id, childListener)
    main.events.clear()
    first.events.clear()
    sibling.events.clear()
    childListener.events.clear()

    registry.updateLocation("w-1", local("/next"))

    assertEquals(listOf("window.location" to one.copy(url = local("/next"))), main.events)
    assertEquals(emptyList<Pair<String, WindowSnapshot>>(), first.events)
    assertEquals(emptyList<Pair<String, WindowSnapshot>>(), sibling.events)
    assertEquals(
      listOf("window.location" to one.copy(url = local("/next"))),
      childListener.events,
    )

    registry.updateLocation("w-1", "https://example.com/")
    registry.updateLocation("w-1", "")
    assertEquals(local("/next"), registry.snapshot("w-1")?.url)
  }

  private fun expectWindowError(expectedName: String, block: () -> Unit) {
    try {
      block()
      fail("Expected WebWindowException($expectedName)")
    } catch (error: WebWindowException) {
      assertEquals(expectedName, error.errorName)
    }
  }
}
