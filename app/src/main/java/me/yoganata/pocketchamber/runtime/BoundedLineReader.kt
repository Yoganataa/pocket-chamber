package me.yoganata.pocketchamber.runtime

import java.io.InputStream
import java.io.InputStreamReader

/**
 * Splits a stream into lines without ever buffering more than [maxChars] characters for a
 * single line. Overlong lines are emitted truncated with a marker and the rest is drained
 * until the next line break.
 */
object BoundedLineReader {
  private const val TRUNCATION_SUFFIX = " ...[truncated]"
  private const val BUFFER_CHARS = 8192

  fun read(input: InputStream, maxChars: Int, onLine: (String) -> Unit) {
    require(maxChars > TRUNCATION_SUFFIX.length + 1) { "maxChars must be larger than $TRUNCATION_SUFFIX" }
    val limit = maxChars - TRUNCATION_SUFFIX.length
    val reader = InputStreamReader(input, Charsets.UTF_8)
    val buffer = CharArray(BUFFER_CHARS)
    val line = StringBuilder(minOf(limit, 256))
    var truncated = false
    var skipLineFeed = false

    fun emit() {
      if (truncated) line.append(TRUNCATION_SUFFIX)
      onLine(line.toString())
      line.setLength(0)
      truncated = false
    }

    while (true) {
      val read = reader.read(buffer)
      if (read < 0) break
      for (index in 0 until read) {
        val ch = buffer[index]
        if (skipLineFeed) {
          skipLineFeed = false
          if (ch == '\n') continue
        }
        when (ch) {
          '\n' -> emit()
          '\r' -> {
            emit()
            skipLineFeed = true
          }
          else -> if (line.length < limit) line.append(ch) else truncated = true
        }
      }
    }
    if (line.isNotEmpty() || truncated) emit()
  }
}
