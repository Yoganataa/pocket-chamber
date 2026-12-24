package me.yoganata.pocketchamber.web

class PermissionRequestGate {
  private val callbacks = mutableListOf<(Boolean) -> Unit>()

  val isPending: Boolean
    get() = callbacks.isNotEmpty()

  fun request(launch: () -> Unit, callback: (Boolean) -> Unit) {
    callbacks.add(callback)
    if (callbacks.size > 1) return
    try {
      launch()
    } catch (error: RuntimeException) {
      complete(false)
    }
  }

  fun complete(granted: Boolean) {
    if (callbacks.isEmpty()) return
    val pending = callbacks.toList()
    callbacks.clear()
    pending.forEach { callback -> callback(granted) }
  }

  fun clear() {
    callbacks.clear()
  }
}
