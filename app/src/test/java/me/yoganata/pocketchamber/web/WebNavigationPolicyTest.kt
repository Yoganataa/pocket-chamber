package me.yoganata.pocketchamber.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebNavigationPolicyTest {
  @Test
  fun localUrlRequiresExactLoopbackHostAndPort() {
    assertTrue(WebNavigationPolicy.isLocalUrl(3100, "http://127.0.0.1:3100/"))
    assertTrue(WebNavigationPolicy.isLocalUrl(3100, "http://127.0.0.1:3100/?session=a"))
    assertFalse(WebNavigationPolicy.isLocalUrl(3100, "http://127.0.0.1:3101/"))
    assertFalse(WebNavigationPolicy.isLocalUrl(3100, "http://localhost:3100/"))
    assertFalse(WebNavigationPolicy.isLocalUrl(3100, "https://127.0.0.1:3100/"))
    assertFalse(WebNavigationPolicy.isLocalUrl(3100, "http://user@127.0.0.1:3100/"))
    assertFalse(WebNavigationPolicy.isLocalUrl(3100, "http://127.0.0.1:3100.evil.test/"))
    assertFalse(WebNavigationPolicy.isLocalUrl(3100, null))
  }

  @Test
  fun localPortReadsOnlyHttpLoopbackUrls() {
    assertEquals(3100, WebNavigationPolicy.localPort("http://127.0.0.1:3100/?surface=desktop"))
    assertEquals(null, WebNavigationPolicy.localPort("https://127.0.0.1:3100/"))
    assertEquals(null, WebNavigationPolicy.localPort("http://user@127.0.0.1:3100/"))
    assertEquals(null, WebNavigationPolicy.localPort("http://localhost:3100/"))
    assertEquals(null, WebNavigationPolicy.localPort("about:blank"))
    assertEquals(null, WebNavigationPolicy.localPort("not a url"))
  }

  @Test
  fun windowUrlsStayOnTheLocalOrigin() {
    assertTrue(WebNavigationPolicy.isAllowedWindowUrl(3100, "about:blank"))
    assertTrue(WebNavigationPolicy.isAllowedWindowUrl(3100, "http://127.0.0.1:3100/"))
    assertFalse(WebNavigationPolicy.isAllowedWindowUrl(3100, "http://127.0.0.1:3101/"))
    assertFalse(WebNavigationPolicy.isAllowedWindowUrl(3100, "https://127.0.0.1:3100/"))
    assertFalse(WebNavigationPolicy.isAllowedWindowUrl(3100, "https://example.com/"))
    assertFalse(WebNavigationPolicy.isAllowedWindowUrl(3100, "javascript:alert(1)"))
    assertFalse(WebNavigationPolicy.isAllowedWindowUrl(3100, "http://u:p@127.0.0.1:3100/"))
  }

  @Test
  fun contextWindowPopupGetsDesktopSurfaceAndKeepsOtherParameters() {
    val owner = "123e4567-e89b-12d3-a456-426614174000"
    assertEquals(
      "http://127.0.0.1:3100/?contextWindow=$owner&surface=desktop",
      WebNavigationPolicy.normalizeWindowUrl(
        3100,
        "http://127.0.0.1:3100/?contextWindow=$owner",
      ),
    )
    assertEquals(
      "http://127.0.0.1:3100/panel?session=abc&contextWindow=$owner&surface=desktop#tab",
      WebNavigationPolicy.normalizeWindowUrl(
        3100,
        "http://127.0.0.1:3100/panel?session=abc&surface=mobile&contextWindow=$owner#tab",
      ),
    )
    assertEquals(
      "http://127.0.0.1:3100/?surface=desktop",
      WebNavigationPolicy.normalizeWindowUrl(3100, "http://127.0.0.1:3100/?surface=desktop"),
    )
    assertEquals("about:blank", WebNavigationPolicy.normalizeWindowUrl(3100, "about:blank"))
    assertNull(WebNavigationPolicy.normalizeWindowUrl(3100, "http://127.0.0.1:3101/?contextWindow=x"))
    assertNull(WebNavigationPolicy.normalizeWindowUrl(3100, "https://example.com/?contextWindow=x"))
    assertNull(WebNavigationPolicy.normalizeWindowUrl(3100, null))
  }

  @Test
  fun detectsDesktopSurfaceQueryParameter() {
    assertTrue(WebNavigationPolicy.usesDesktopSurface("http://127.0.0.1:3100/?surface=desktop"))
    assertTrue(WebNavigationPolicy.usesDesktopSurface("http://127.0.0.1:3100/?session=a&surface=desktop"))
    assertTrue(WebNavigationPolicy.usesDesktopSurface("http://127.0.0.1:3100/?contextWindow=o&surface=desktop"))
    assertFalse(WebNavigationPolicy.usesDesktopSurface("http://127.0.0.1:3100/"))
    assertFalse(WebNavigationPolicy.usesDesktopSurface("http://127.0.0.1:3100/?surface=mobile"))
    assertFalse(WebNavigationPolicy.usesDesktopSurface("http://127.0.0.1:3100/?surface=desktopx"))
    assertFalse(WebNavigationPolicy.usesDesktopSurface(null))
  }

  @Test
  fun navigationClassificationRoutesExternalLinksOut() {
    assertEquals(NavigationAction.LOCAL, WebNavigationPolicy.classify(3100, "http://127.0.0.1:3100/a"))
    assertEquals(NavigationAction.INTERNAL, WebNavigationPolicy.classify(3100, "blob:http://127.0.0.1:3100/abc"))
    assertEquals(NavigationAction.INTERNAL, WebNavigationPolicy.classify(3100, "data:text/plain,hi"))
    assertEquals(NavigationAction.INTERNAL, WebNavigationPolicy.classify(3100, "about:blank"))
    assertEquals(NavigationAction.EXTERNAL, WebNavigationPolicy.classify(3100, "https://example.com/"))
    assertEquals(NavigationAction.EXTERNAL, WebNavigationPolicy.classify(3100, "mailto:test@example.com"))
    assertEquals(NavigationAction.EXTERNAL, WebNavigationPolicy.classify(3100, "tel:+1234"))
    assertEquals(NavigationAction.BLOCK, WebNavigationPolicy.classify(3100, "javascript:alert(1)"))
    assertEquals(NavigationAction.BLOCK, WebNavigationPolicy.classify(3100, "intent://example"))
    assertEquals(NavigationAction.BLOCK, WebNavigationPolicy.classify(3100, null))

    assertTrue(WebNavigationPolicy.isExternalBrowserUrl(3100, "https://example.com/"))
    assertTrue(WebNavigationPolicy.isExternalBrowserUrl(3100, "mailto:test@example.com"))
    assertTrue(WebNavigationPolicy.isExternalBrowserUrl(3100, "tel:+1234"))
    assertFalse(WebNavigationPolicy.isExternalBrowserUrl(3100, "http://127.0.0.1:3100/"))
    assertFalse(WebNavigationPolicy.isExternalBrowserUrl(3100, "javascript:alert(1)"))
  }
}
