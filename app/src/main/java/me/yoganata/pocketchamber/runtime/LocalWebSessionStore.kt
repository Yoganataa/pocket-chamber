package me.yoganata.pocketchamber.runtime

/** Holds the session cookie installed into the local WebView for the active loopback server. */
class LocalWebSessionStore {
  private var port: Int = 0
  private var cookie: WebSessionCookie? = null

  @Synchronized
  fun set(port: Int, cookie: WebSessionCookie) {
    this.port = port
    this.cookie = cookie
  }

  @Synchronized
  fun cookieFor(port: Int): WebSessionCookie? = cookie?.takeIf { this.port == port }

  @Synchronized
  fun clear() {
    port = 0
    cookie = null
  }
}
