package me.yoganata.pocketchamber.web

import java.net.URI

enum class NavigationAction {
  LOCAL,
  INTERNAL,
  EXTERNAL,
  BLOCK,
}

object WebNavigationPolicy {
  private val EXTERNAL_SCHEMES = setOf("http", "https", "mailto", "tel")
  private val INTERNAL_SCHEMES = setOf("about", "data", "blob")

  fun parse(raw: String?): URI? {
    if (raw.isNullOrBlank()) return null
    return try {
      URI(raw)
    } catch (_: Exception) {
      null
    }
  }

  fun isLocalUrl(port: Int, raw: String?): Boolean {
    val uri = parse(raw) ?: return false
    return uri.scheme.equals("http", ignoreCase = true) &&
      uri.host == "127.0.0.1" &&
      uri.port == port &&
      uri.userInfo == null
  }

  fun localPort(raw: String?): Int? {
    val uri = parse(raw) ?: return null
    if (!uri.scheme.equals("http", ignoreCase = true)) return null
    if (uri.host != "127.0.0.1" || uri.userInfo != null) return null
    return uri.port.takeIf { it in 1..65535 }
  }

  fun usesDesktopSurface(raw: String?): Boolean {
    val query = parse(raw)?.rawQuery ?: return false
    return query.split('&').any { part ->
      part.substringBefore('=') == "surface" && part.substringAfter('=', "") == "desktop"
    }
  }

  fun isAllowedWindowUrl(raw: String?): Boolean {
    if (raw == "about:blank") return true
    val uri = parse(raw) ?: return false
    return uri.scheme.equals("http", ignoreCase = true) &&
      uri.host == "127.0.0.1" &&
      uri.port in 1..65535 &&
      uri.userInfo == null
  }

  fun isAllowedWindowUrl(port: Int, raw: String?): Boolean {
    if (raw == "about:blank") return true
    return isLocalUrl(port, raw)
  }

  /**
   * Keeps every browser window on the local origin. Context panel windows are regular app pages
   * that read the owner id from the query string, so mark them as the desktop surface to keep the
   * detached panel renderable on phone-sized devices.
   */
  fun normalizeWindowUrl(port: Int, raw: String?): String? {
    if (raw == null) return null
    if (raw == "about:blank") return raw
    if (!isAllowedWindowUrl(port, raw)) return null
    val uri = parse(raw) ?: return null
    val rawQuery = uri.rawQuery ?: return raw
    val parts = rawQuery.split('&').filter { it.isNotEmpty() }
    if (parts.none { part -> part.substringBefore('=') == "contextWindow" }) return raw
    val updated = parts.filterNot { part -> part.substringBefore('=') == "surface" }.toMutableList()
    updated.add("surface=desktop")
    return buildString {
      append(uri.scheme.lowercase()).append("://").append(uri.rawAuthority)
      append(uri.rawPath ?: "")
      append('?').append(updated.joinToString("&"))
      uri.rawFragment?.let { fragment -> append('#').append(fragment) }
    }
  }

  fun classify(port: Int, raw: String?): NavigationAction {
    val uri = parse(raw) ?: return NavigationAction.BLOCK
    val scheme = uri.scheme?.lowercase() ?: return NavigationAction.BLOCK
    if (isLocalUrl(port, raw)) return NavigationAction.LOCAL
    if (scheme in INTERNAL_SCHEMES) return NavigationAction.INTERNAL
    if (scheme in EXTERNAL_SCHEMES) return NavigationAction.EXTERNAL
    return NavigationAction.BLOCK
  }

  fun isExternalBrowserUrl(port: Int, raw: String?): Boolean {
    val uri = parse(raw) ?: return false
    val scheme = uri.scheme?.lowercase() ?: return false
    if (scheme == "mailto" || scheme == "tel") return true
    if (scheme != "http" && scheme != "https") return false
    return !isLocalUrl(port, raw)
  }
}
