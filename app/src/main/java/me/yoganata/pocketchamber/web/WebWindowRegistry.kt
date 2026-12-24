package me.yoganata.pocketchamber.web

data class WindowSnapshot(
  val id: String,
  val name: String,
  val url: String,
  val ownerId: String?,
  val alive: Boolean,
)

interface WindowListener {
  fun onWindowEvent(event: String, window: WindowSnapshot)
}

interface WindowLauncher {
  fun launch(window: WindowSnapshot)
  fun bringToFront(windowId: String)
  fun navigate(windowId: String, url: String)
  fun close(windowId: String)
}

class WebWindowException(val errorName: String, message: String) : Exception(message)

/**
 * Tracks host-owned browser windows and their opener relationships. URLs are validated by the
 * caller-facing bridge before reaching this registry; this layer owns naming, reuse, focus, closure
 * and event fan-out so one Android Activity can act as one same-origin browser window.
 */
class WebWindowRegistry(
  private val launcher: WindowLauncher,
  private val isAllowedUrl: (String) -> Boolean = { WebNavigationPolicy.isAllowedWindowUrl(it) },
  private val maxPopupWindows: Int = DEFAULT_MAX_POPUP_WINDOWS,
) {
  private data class Record(
    val id: String,
    var name: String,
    var url: String,
    val ownerId: String?,
    var listener: WindowListener?,
    var alive: Boolean = true,
  ) {
    fun snapshot(): WindowSnapshot = WindowSnapshot(id, name, url, ownerId, alive)
  }

  private val records = LinkedHashMap<String, Record>()

  @Synchronized
  fun registerMain(listener: WindowListener, url: String = ""): WindowSnapshot {
    val existing = records[MAIN_WINDOW_ID]
    if (existing != null && existing.alive) {
      existing.listener = listener
      if (url.isNotEmpty() && isAllowedUrl(url)) existing.url = url
      return existing.snapshot()
    }
    records.remove(MAIN_WINDOW_ID)
    val record = Record(
      id = MAIN_WINDOW_ID,
      name = "",
      url = if (url.isNotEmpty() && isAllowedUrl(url)) url else "",
      ownerId = null,
      listener = listener,
    )
    records[MAIN_WINDOW_ID] = record
    return record.snapshot()
  }

  @Synchronized
  fun registerPopup(
    windowId: String,
    ownerId: String?,
    name: String,
    url: String,
    listener: WindowListener?,
  ): WindowSnapshot {
    validateWindowId(windowId)
    val normalizedName = normalizeName(name)
    val normalizedUrl = url.ifBlank { "about:blank" }
    if (!isAllowedUrl(normalizedUrl)) {
      throw WebWindowException("SecurityError", "Popup URL must stay on the local origin.")
    }
    val existing = records[windowId]
    if (existing != null && existing.alive) {
      existing.listener = listener ?: existing.listener
      if (existing.url.isBlank()) existing.url = normalizedUrl
      if (existing.name.isBlank()) existing.name = normalizedName
      return existing.snapshot()
    }
    val record = Record(
      id = windowId,
      name = normalizedName,
      url = normalizedUrl,
      ownerId = ownerId,
      listener = listener,
    )
    records[windowId] = record
    return record.snapshot()
  }

  @Synchronized
  fun bindListener(windowId: String, listener: WindowListener): WindowSnapshot? {
    val record = records[windowId]?.takeIf { it.alive } ?: return null
    record.listener = listener
    return record.snapshot()
  }

  @Synchronized
  fun open(
    requesterId: String,
    windowId: String,
    name: String,
    url: String,
  ): WindowSnapshot {
    val requester = requireAlive(requesterId)
    validateWindowId(windowId)
    if (windowId == MAIN_WINDOW_ID) {
      throw WebWindowException("InvalidStateError", "That window id is reserved.")
    }
    if (records.containsKey(windowId)) {
      throw WebWindowException("InvalidStateError", "A window with that id is already open.")
    }
    val normalizedUrl = url.ifBlank { "about:blank" }
    if (!isAllowedUrl(normalizedUrl)) {
      throw WebWindowException("SecurityError", "Popup URL must stay on the local origin.")
    }
    val popupCount = records.values.count { record -> record.alive && record.id != MAIN_WINDOW_ID }
    if (popupCount >= maxPopupWindows) {
      throw WebWindowException("QuotaExceededError", "Too many windows are open.")
    }
    val record = Record(
      id = windowId,
      name = normalizeName(name),
      url = normalizedUrl,
      ownerId = requester.id,
      listener = null,
    )
    records[windowId] = record
    try {
      launcher.launch(record.snapshot())
    } catch (error: Exception) {
      records.remove(windowId)
      if (error is WebWindowException) throw error
      throw WebWindowException("NotSupportedError", error.message ?: "Unable to open a new window.")
    }
    val snapshot = record.snapshot()
    notify(requiresListener(requester.id), "window.opened", snapshot)
    return snapshot
  }

  @Synchronized
  fun reuse(
    requesterId: String,
    targetId: String,
    name: String?,
    url: String?,
  ): WindowSnapshot {
    requireAlive(requesterId)
    val target = records[targetId]?.takeIf { it.alive }
      ?: throw WebWindowException("InvalidStateError", "The window is no longer open.")
    ensureOwned(requesterId, target)
    if (!name.isNullOrBlank()) target.name = normalizeName(name)
    if (!url.isNullOrEmpty() && url != target.url) {
      if (!isAllowedUrl(url)) {
        throw WebWindowException("SecurityError", "Popup URL must stay on the local origin.")
      }
      updateLocationInternal(target, url)
      launcher.navigate(target.id, url)
    }
    launcher.bringToFront(target.id)
    return target.snapshot()
  }

  @Synchronized
  fun updateLocation(windowId: String, url: String) {
    val record = records[windowId]?.takeIf { it.alive } ?: return
    if (url.isEmpty() || url == record.url || !isAllowedUrl(url)) return
    updateLocationInternal(record, url)
  }

  @Synchronized
  fun focusByRequest(requesterId: String, targetId: String) {
    val requester = requireAlive(requesterId)
    val target = records[targetId]?.takeIf { it.alive }
      ?: throw WebWindowException("InvalidStateError", "The window is no longer open.")
    val allowed = target.id == requester.id ||
      target.ownerId == requester.id ||
      requester.ownerId == target.id
    if (!allowed) {
      throw WebWindowException("NotAllowedError", "That window cannot be focused from this window.")
    }
    launcher.bringToFront(target.id)
  }

  @Synchronized
  fun closeByRequest(requesterId: String, targetId: String) {
    val requester = requireAlive(requesterId)
    val target = records[targetId]?.takeIf { it.alive } ?: return
    if (target.id != requester.id) ensureOwned(requesterId, target)
    closeInternal(target.id)
  }

  @Synchronized
  fun closeWindow(windowId: String) {
    closeInternal(windowId)
  }

  @Synchronized
  fun children(ownerId: String): List<WindowSnapshot> =
    records.values.filter { it.alive && it.ownerId == ownerId }.map { it.snapshot() }

  @Synchronized
  fun opener(windowId: String): WindowSnapshot? {
    val record = records[windowId]?.takeIf { it.alive } ?: return null
    val ownerId = record.ownerId ?: return null
    return records[ownerId]?.takeIf { it.alive }?.snapshot()
  }

  @Synchronized
  fun snapshot(windowId: String): WindowSnapshot? = records[windowId]?.snapshot()

  @Synchronized
  fun isAlive(windowId: String): Boolean = records[windowId]?.alive == true

  private fun updateLocationInternal(record: Record, url: String) {
    record.url = url
    val snapshot = record.snapshot()
    record.ownerId?.let { ownerId ->
      records[ownerId]?.takeIf { it.alive }?.let { owner ->
        notify(owner, "window.location", snapshot)
      }
    }
    for (child in records.values.toList()) {
      if (child.alive && child.ownerId == record.id) {
        notify(child, "window.location", snapshot)
      }
    }
  }

  private fun closeInternal(windowId: String) {
    val record = records.remove(windowId) ?: return
    record.alive = false
    val closedSnapshot = record.snapshot()
    val parent = record.ownerId?.let { records[it]?.takeIf { owner -> owner.alive } }
    val children = records.values.filter { it.alive && it.ownerId == record.id }
    if (parent != null) notify(parent, "window.closed", closedSnapshot)
    for (child in children) notify(child, "window.closed", closedSnapshot)
    for (child in children.toList()) closeInternal(child.id)
    if (record.id != MAIN_WINDOW_ID) launcher.close(record.id)
  }

  private fun ensureOwned(requesterId: String, target: Record) {
    if (target.ownerId != requesterId) {
      throw WebWindowException("NotAllowedError", "That window belongs to another window.")
    }
  }

  private fun requireAlive(windowId: String): Record =
    records[windowId]?.takeIf { it.alive }
      ?: throw WebWindowException("InvalidStateError", "This window is no longer open.")

  private fun requiresListener(windowId: String): Record? = records[windowId]?.takeIf { it.alive }

  private fun notify(record: Record?, event: String, snapshot: WindowSnapshot) {
    if (record == null || !record.alive) return
    record.listener?.onWindowEvent(event, snapshot)
  }

  private fun validateWindowId(windowId: String) {
    if (!WINDOW_ID_PATTERN.matches(windowId)) {
      throw WebWindowException("TypeError", "Invalid window id.")
    }
  }

  private fun normalizeName(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.length > MAX_WINDOW_NAME_LENGTH || trimmed.any { it.code < 0x20 || it.code == 0x7f }) {
      throw WebWindowException("TypeError", "Invalid window name.")
    }
    return trimmed.ifEmpty { "_blank" }
  }

  companion object {
    const val MAIN_WINDOW_ID = "main"
    private const val DEFAULT_MAX_POPUP_WINDOWS = 8
    private const val MAX_WINDOW_NAME_LENGTH = 128
    private val WINDOW_ID_PATTERN = Regex("^[A-Za-z0-9._-]{1,64}$")
  }
}
