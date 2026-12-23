package me.yoganata.pocketchamber.runtime

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogStoreTest {
  @Test
  fun keepsBoundedRingBufferAndTagsStreams() {
    val store = LogStore(capacity = 3)
    store.append(LogSource.STDOUT, "one")
    store.append(LogSource.STDERR, "two")
    store.appendSystem("three")
    store.append(LogSource.STDOUT, "four")
    val lines = store.lines.value
    assertEquals(3, lines.size)
    assertEquals("two", lines[0].text)
    assertEquals(LogSource.STDERR, lines[0].source)
    assertEquals(LogSource.SYSTEM, lines[1].source)
    assertEquals(LogSource.STDOUT, lines[2].source)
    assertEquals("[out] four", lines[2].render())
  }

  @Test
  fun redactsRawSecretsAndBasicAuthInStoredAndMirroredLogs() {
    val redactor = SecretRedactor()
    val mirrored = ArrayList<String>()
    val store = LogStore(capacity = 10, redactor = redactor, mirror = { mirrored.add(it) })
    val secret = "correct-horse-battery-staple-123"
    redactor.register(secret)
    val basic = Base64.getEncoder().encodeToString("opencode:$secret".toByteArray(Charsets.UTF_8))
    store.append(LogSource.STDOUT, "password=$secret")
    store.append(LogSource.STDERR, "Authorization: Basic $basic")
    store.appendSystem("normal line")
    val lines = store.lines.value
    assertEquals("password=${SecretRedactor.REDACTED}", lines[0].text)
    assertEquals("Authorization: Basic ${SecretRedactor.REDACTED}", lines[1].text)
    assertEquals("normal line", lines[2].text)
    assertFalse(lines.any { it.text.contains(secret) })
    assertFalse(lines.any { it.text.contains(basic) })
    assertFalse(mirrored.any { it.contains(secret) })
    assertFalse(mirrored.any { it.contains(basic) })
  }

  @Test
  fun truncatesLongLinesAndClears() {
    val store = LogStore(capacity = 5)
    store.appendSystem("x".repeat(LogStore.MAX_LINE_CHARS + 500))
    assertEquals(LogStore.MAX_LINE_CHARS, store.lines.value.single().text.length)
    store.clear()
    assertTrue(store.lines.value.isEmpty())
  }

  @Test
  fun ignoresVeryShortRedactionSecrets() {
    val redactor = SecretRedactor()
    redactor.register("abc")
    assertEquals("abc stays", redactor.redact("abc stays"))
  }
}
