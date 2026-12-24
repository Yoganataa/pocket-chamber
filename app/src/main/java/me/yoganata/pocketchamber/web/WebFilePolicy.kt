package me.yoganata.pocketchamber.web

import java.io.File

object WebFilePolicy {
  private const val MAX_FILE_NAME_LENGTH = 120
  private const val DEFAULT_FILE_NAME = "download"
  private const val DEFAULT_MIME_TYPE = "application/octet-stream"
  private val MIME_PATTERN = Regex("^[A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.+-]+$")
  private val TRANSFER_ID_PATTERN = Regex("^[A-Za-z0-9._-]{1,128}$")
  private val ENCODED_DISPOSITION_PATTERN = Regex(
    "filename\\*\\s*=\\s*(?:\"([^\"]+)\"|([^;]+))",
    RegexOption.IGNORE_CASE,
  )
  private val PLAIN_DISPOSITION_PATTERN = Regex(
    "filename\\s*=\\s*(?:\"([^\"]+)\"|([^;]+))",
    RegexOption.IGNORE_CASE,
  )

  fun localOrigin(port: Int): String = "http://127.0.0.1:$port"

  fun sanitizeFileName(raw: String?, fallback: String = DEFAULT_FILE_NAME): String {
    val baseFallback = fallback.takeIf { it.isNotBlank() } ?: DEFAULT_FILE_NAME
    val candidate = raw.orEmpty()
      .substringAfterLast('/')
      .substringAfterLast('\\')
      .filter { character -> character.code >= 0x20 && character.code != 0x7f }
      .trim()
    if (candidate.isEmpty() || candidate == "." || candidate == "..") {
      return truncate(baseFallback)
    }
    return truncate(candidate)
  }

  private fun truncate(name: String): String {
    if (name.length <= MAX_FILE_NAME_LENGTH) return name
    val dot = name.lastIndexOf('.')
    if (dot > 0 && name.length - dot <= 16) {
      val extension = name.substring(dot)
      val baseLimit = (MAX_FILE_NAME_LENGTH - extension.length).coerceAtLeast(1)
      return name.substring(0, baseLimit) + extension
    }
    return name.substring(0, MAX_FILE_NAME_LENGTH)
  }

  fun sanitizeMimeType(raw: String?): String {
    val base = raw.orEmpty().substringBefore(';').trim().lowercase()
    return if (base.isNotEmpty() && base.length <= 128 && MIME_PATTERN.matches(base)) {
      base
    } else {
      DEFAULT_MIME_TYPE
    }
  }

  fun isValidTransferId(value: String?): Boolean =
    value != null && TRANSFER_ID_PATTERN.matches(value)

  fun fileNameFromDisposition(header: String?): String {
    if (header.isNullOrBlank()) return ""
    val encodedMatch = ENCODED_DISPOSITION_PATTERN.find(header)
    val encoded = encodedMatch?.let { match -> match.groupValues[1].ifEmpty { match.groupValues[2] } }
      ?.trim()
      ?.trim('"')
    if (!encoded.isNullOrEmpty()) {
      val encodedValue = encoded.substringAfter("''", encoded)
      if (encodedValue.isNotEmpty()) return decodePercentEncoded(encodedValue)
    }
    val plainMatch = PLAIN_DISPOSITION_PATTERN.find(header)
    return plainMatch?.let { match -> match.groupValues[1].ifEmpty { match.groupValues[2] } }
      ?.trim()
      ?.trim('"')
      .orEmpty()
  }

  private fun decodePercentEncoded(value: String): String {
    return try {
      java.net.URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
    } catch (error: IllegalArgumentException) {
      value
    }
  }

  fun uniqueFile(directory: File, fileName: String): File {
    val safeName = sanitizeFileName(fileName)
    val first = File(directory, safeName)
    if (!first.exists()) return first

    val dot = safeName.lastIndexOf('.')
    val base = if (dot > 0) safeName.substring(0, dot) else safeName
    val extension = if (dot > 0) safeName.substring(dot) else ""
    var index = 1
    while (true) {
      val candidate = File(directory, "$base ($index)$extension")
      if (!candidate.exists()) return candidate
      index++
    }
  }
}
