package me.yoganata.pocketchamber.runtime

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BoundedLineReaderTest {
  @Test
  fun splitsLfCrLfAndCrAndKeepsFinalLine() {
    val lines = ArrayList<String>()
    val input = "one\ntwo\r\nthree\rfour\nfive".toByteArray(Charsets.UTF_8)
    BoundedLineReader.read(ByteArrayInputStream(input), maxChars = 40) { lines.add(it) }
    assertEquals(listOf("one", "two", "three", "four", "five"), lines)
  }

  @Test
  fun truncatesOverlongLineAndDrainsRemainderBeforeNextLine() {
    val lines = ArrayList<String>()
    val suffix = " ...[truncated]"
    val maxChars = 32
    val input = ("x".repeat(200) + "\nnext\n" + "é".repeat(200)).toByteArray(Charsets.UTF_8)
    BoundedLineReader.read(ByteArrayInputStream(input), maxChars) { lines.add(it) }
    assertEquals(3, lines.size)
    assertEquals(maxChars, lines[0].length)
    assertEquals("x".repeat(maxChars - suffix.length) + suffix, lines[0])
    assertEquals("next", lines[1])
    assertEquals(maxChars, lines[2].length)
    assertTrue(lines[2].endsWith(suffix))
  }

  @Test(expected = IllegalArgumentException::class)
  fun rejectsLimitTooSmallForMarker() {
    BoundedLineReader.read(ByteArrayInputStream(ByteArray(0)), maxChars = 8) { }
  }
}
