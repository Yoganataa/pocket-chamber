package me.yoganata.pocketchamber.runtime

import java.util.Base64
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class LogSource { STDOUT, STDERR, SYSTEM }

data class LogLine(
  val source: LogSource,
  val text: String,
) {
  fun render(): String =
    when (source) {
      LogSource.STDOUT -> "[out] $text"
      LogSource.STDERR -> "[err] $text"
      LogSource.SYSTEM -> "[sys] $text"
    }
}

class SecretRedactor {
  private val secrets = CopyOnWriteArraySet<String>()

  fun register(secret: String) {
    val trimmed = secret.trim()
    if (trimmed.length >= MIN_SECRET_LENGTH) secrets.add(trimmed)
  }

  fun redact(text: String): String {
    var result = text
    val ordered = secrets.sortedByDescending { it.length }
    for (secret in ordered) {
      result = result.replace(secret, REDACTED)
      val basic = Base64.getEncoder().encodeToString("opencode:$secret".toByteArray(Charsets.UTF_8))
      result = result.replace(basic, REDACTED)
    }
    return result
  }

  fun clear() {
    secrets.clear()
  }

  companion object {
    const val REDACTED = "***"
    private const val MIN_SECRET_LENGTH = 6
  }
}

/** Bounded, thread-safe log ring buffer; passwords are redacted before storage and logging. */
class LogStore(
  private val capacity: Int = DEFAULT_CAPACITY,
  private val redactor: SecretRedactor = SecretRedactor(),
  private val mirror: (String) -> Unit = {},
) {
  init {
    require(capacity > 0) { "Log capacity must be positive" }
  }

  private val _lines = MutableStateFlow<List<LogLine>>(emptyList())
  val lines: StateFlow<List<LogLine>> = _lines.asStateFlow()
  private val lock = Any()

  fun append(line: LogLine) {
    val sanitized = redactor.redact(line.text).take(MAX_LINE_CHARS)
    val rendered = LogLine(line.source, sanitized)
    synchronized(lock) {
      _lines.value = (_lines.value + rendered).takeLast(capacity)
    }
    mirror(rendered.render())
  }

  fun append(source: LogSource, text: String) {
    append(LogLine(source, text))
  }

  fun appendSystem(text: String) {
    append(LogSource.SYSTEM, text)
  }

  fun clear() {
    synchronized(lock) { _lines.value = emptyList() }
  }

  companion object {
    const val DEFAULT_CAPACITY = 2000
    const val MAX_LINE_CHARS = 4000
  }
}
