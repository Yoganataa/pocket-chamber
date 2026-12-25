package me.yoganata.pocketchamber.runtime

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

data class ContentRange(
  val start: Long,
  val end: Long,
  val total: Long?,
)

data class CustomSource(
  val url: String,
  val sha256: String,
)

/**
 * HTTPS-only downloader with SHA-256 verification and Range-based resume. Incomplete `.part`
 * files are kept across network failures and cancellation so the next attempt resumes.
 */
class HttpDownloader {
  /** Fetches a small HTTPS text document, rejecting responses larger than [maxBytes]. */
  suspend fun fetchText(
    url: String,
    maxBytes: Int,
    connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
    readTimeoutMs: Int = READ_TIMEOUT_MS,
  ): String {
    require(maxBytes > 0) { "maxBytes must be positive" }
    require(connectTimeoutMs > 0) { "connectTimeoutMs must be positive" }
    require(readTimeoutMs > 0) { "readTimeoutMs must be positive" }
    return withContext(Dispatchers.IO) {
      val connection = try {
        openConnection(
          url,
          rangeFrom = 0,
          connectTimeoutMs = connectTimeoutMs,
          readTimeoutMs = readTimeoutMs,
        )
      } catch (e: RangeRejectedException) {
        throw RuntimeFailure("download", "HTTP 416 for ${safeUrl(url)}")
      }
      try {
        if (connection.responseCode != HttpURLConnection.HTTP_OK) {
          throw RuntimeFailure(
            "download",
            "Unexpected HTTP ${connection.responseCode} while fetching ${safeUrl(url)}",
          )
        }
        connection.inputStream.use { input ->
          val output = java.io.ByteArrayOutputStream()
          val buffer = ByteArray(READ_TEXT_BUFFER_BYTES)
          while (true) {
            coroutineContext.ensureActive()
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            if (output.size() + read > maxBytes) {
              throw RuntimeFailure(
                "download",
                "Response from ${safeUrl(url)} exceeded $maxBytes bytes.",
              )
            }
            output.write(buffer, 0, read)
          }
          output.toString(Charsets.UTF_8.name())
        }
      } catch (e: RuntimeFailure) {
        throw e
      } catch (e: IOException) {
        throw RuntimeFailure(
          "download",
          "Failed to fetch ${safeUrl(url)}: ${e.message ?: e::class.java.simpleName}",
          "Check network connectivity and retry.",
          e,
        )
      } finally {
        connection.disconnect()
      }
    }
  }

  suspend fun ensureDownloaded(
    url: String,
    destination: File,
    expectedSha256: String,
    expectedBytes: Long,
    onBytes: (done: Long, total: Long) -> Unit,
  ) {
    val expected = normalizeSha256(expectedSha256)
    val expectedSize = expectedBytes.coerceAtLeast(0)
    if (destination.isFile && (expectedSize == 0L || destination.length() == expectedSize) && sha256(destination) == expected) {
      val size = destination.length()
      onBytes(size, if (expectedSize > 0) expectedSize else size)
      return
    }
    if (destination.exists() && !destination.delete()) {
      throw RuntimeFailure("download", "Unable to remove stale cached file: ${destination.name}")
    }
    val parent = destination.parentFile
      ?: throw RuntimeFailure("download", "Destination has no parent directory: ${destination.absolutePath}")
    if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
      throw RuntimeFailure("storage", "Unable to create download directory: ${parent.absolutePath}")
    }
    val part = File(parent, destination.name + ".part")

    withContext(Dispatchers.IO) {
      if (part.exists() && expectedSize > 0 && part.length() > expectedSize) {
        if (!part.delete()) {
          throw RuntimeFailure("download", "Unable to remove oversized partial file: ${part.name}")
        }
      }
      var existing = if (part.isFile) part.length() else 0L
      if (expectedSize > 0 && existing == expectedSize) {
        if (sha256(part) == expected) {
          commit(part, destination)
          onBytes(expectedSize, expectedSize)
          return@withContext
        }
        if (!part.delete()) {
          throw RuntimeFailure("download", "Unable to remove invalid partial file: ${part.name}")
        }
        existing = 0L
      }

      try {
        val connection = openConnection(url, rangeFrom = existing)
        try {
          val code = connection.responseCode
          var downloaded = existing
          val append: Boolean
          val total: Long
          when (code) {
            HttpURLConnection.HTTP_PARTIAL -> {
              val range = parseContentRange(connection.getHeaderField("Content-Range"))
                ?: throw RuntimeFailure(
                  "download",
                  "Server returned HTTP 206 without a valid Content-Range header for ${safeUrl(url)}",
                )
              if (range.start != existing) {
                throw RuntimeFailure(
                  "download",
                  "Server resumed at byte ${range.start} but ${existing} were requested.",
                )
              }
              if (range.total != null && expectedSize > 0 && range.total != expectedSize) {
                part.delete()
                throw RuntimeFailure(
                  "verify",
                  "Remote file size changed for ${destination.name}: expected $expectedSize bytes, server reports ${range.total}.",
                  "The pinned artifact may have changed. Clear the partial download and retry.",
                )
              }
              append = true
              val contentLength = connection.contentLengthLong
              total = when {
                expectedSize > 0 -> expectedSize
                range.total != null -> range.total
                contentLength > 0 -> existing + contentLength
                else -> 0L
              }
            }
            HttpURLConnection.HTTP_OK -> {
              append = false
              downloaded = 0L
              val contentLength = connection.contentLengthLong
              total = when {
                expectedSize > 0 -> expectedSize
                contentLength > 0 -> contentLength
                else -> 0L
              }
            }
            else -> throw RuntimeFailure("download", "Unexpected HTTP $code while downloading ${safeUrl(url)}")
          }
          downloadBody(connection, part, append, downloaded, total, expectedSize, onBytes)
        } finally {
          connection.disconnect()
        }

        val finalSize = part.length()
        if (expectedSize > 0 && finalSize < expectedSize) {
          throw RuntimeFailure(
            "download",
            "Incomplete download for ${destination.name}: $finalSize / $expectedSize bytes.",
            "Check network connectivity and retry; the partial download resumes automatically.",
          )
        }
        if (expectedSize > 0 && finalSize > expectedSize) {
          part.delete()
          throw RuntimeFailure(
            "verify",
            "Downloaded file ${destination.name} exceeded its pinned size ($finalSize > $expectedSize bytes).",
          )
        }
        val actual = sha256(part)
        if (actual != expected) {
          part.delete()
          throw RuntimeFailure(
            "verify",
            "SHA-256 mismatch for ${destination.name}: expected $expected, got $actual",
            "Refusing to use a file that does not match the pinned checksum.",
          )
        }
        val total = if (expectedSize > 0) expectedSize else finalSize
        onBytes(finalSize, total)
        commit(part, destination)
      } catch (e: CancellationException) {
        // Keep the partial file so cancellation behaves like an interrupted transfer.
        throw e
      } catch (e: RangeRejectedException) {
        part.delete()
        throw RuntimeFailure(
          "download",
          "Server rejected the resume offset for ${destination.name} (HTTP 416).",
          "The partial file was discarded; retry to download from the beginning.",
          e,
        )
      } catch (e: RuntimeFailure) {
        throw e
      } catch (e: IOException) {
        throw RuntimeFailure(
          "download",
          "Failed to download ${destination.name}: ${e.message ?: e::class.java.simpleName}",
          "Check network connectivity and retry; the partial download resumes automatically.",
          e,
        )
      }
    }
  }

  suspend fun ensureCustomDownloaded(
    url: String,
    userSha256: String,
    destination: File,
    expectedBytes: Long = 0L,
    onBytes: (done: Long, total: Long) -> Unit,
  ) {
    val source = validateCustomSource(url, userSha256)
    ensureDownloaded(source.url, destination, source.sha256, expectedBytes, onBytes)
  }

  private suspend fun downloadBody(
    connection: HttpsURLConnection,
    part: File,
    append: Boolean,
    startOffset: Long,
    total: Long,
    expectedSize: Long,
    onBytes: (done: Long, total: Long) -> Unit,
  ) {
    var downloaded = startOffset
    var lastReport = 0L
    var exceeded = false
    connection.inputStream.use { input ->
      FileOutputStream(part, append).use { output ->
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
          coroutineContext.ensureActive()
          val maxToRead = if (expectedSize > 0) {
            val remainingAllowed = expectedSize - downloaded + 1
            minOf(buffer.size.toLong(), remainingAllowed.coerceAtLeast(1)).toInt()
          } else {
            buffer.size
          }
          val read = input.read(buffer, 0, maxToRead)
          if (read < 0) break
          if (read == 0) continue
          output.write(buffer, 0, read)
          downloaded += read
          if (expectedSize > 0 && downloaded > expectedSize) {
            exceeded = true
            break
          }
          val now = System.nanoTime()
          val progressTotal = if (total > 0) total else downloaded
          if (now - lastReport >= PROGRESS_INTERVAL_NS || (total > 0 && downloaded >= total)) {
            lastReport = now
            onBytes(downloaded.coerceAtMost(progressTotal), progressTotal)
          }
        }
      }
    }
    if (exceeded) {
      part.delete()
      throw RuntimeFailure(
        "verify",
        "Downloaded data exceeded the pinned size ($expectedSize bytes).",
        "The server sent more data than expected; the partial file was discarded.",
      )
    }
    val progressTotal = if (total > 0) total else downloaded
    onBytes(downloaded.coerceAtMost(progressTotal), progressTotal)
  }

  private fun commit(part: File, destination: File) {
    try {
      FileTrees.moveAtomically(part, destination)
    } catch (e: IOException) {
      throw RuntimeFailure(
        "download",
        "Unable to commit downloaded file: ${destination.name}: ${e.message}",
        cause = e,
      )
    }
  }

  private fun openConnection(
    url: String,
    rangeFrom: Long,
    connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
    readTimeoutMs: Int = READ_TIMEOUT_MS,
  ): HttpsURLConnection {
    var current = parseDownloadUrl(url)
    repeat(MAX_REDIRECTS + 1) {
      val connection = current.openConnection() as HttpsURLConnection
      connection.instanceFollowRedirects = false
      connection.connectTimeout = connectTimeoutMs
      connection.readTimeout = readTimeoutMs
      connection.setRequestProperty("Accept-Encoding", "identity")
      connection.setRequestProperty("User-Agent", "openchamber-runtime/2.0")
      if (rangeFrom > 0) {
        connection.setRequestProperty("Range", "bytes=$rangeFrom-")
      }
      val code = try {
        connection.responseCode
      } catch (e: IOException) {
        connection.disconnect()
        throw e
      }
      when (code) {
        HttpURLConnection.HTTP_OK, HttpURLConnection.HTTP_PARTIAL -> return connection
        301, 302, 303, 307, 308 -> {
          val location = connection.getHeaderField("Location")
          connection.disconnect()
          if (location.isNullOrBlank()) {
            throw RuntimeFailure("download", "HTTP $code redirect without Location for ${safeUrl(current.toString())}")
          }
          current = parseDownloadUrl(URL(current, location).toString())
        }
        416 -> {
          connection.disconnect()
          throw RangeRejectedException()
        }
        else -> {
          val detail = readErrorDetail(connection)
          connection.disconnect()
          throw RuntimeFailure(
            "download",
            "HTTP $code for ${safeUrl(current.toString())}${if (detail.isBlank()) "" else ": $detail"}",
          )
        }
      }
    }
    throw RuntimeFailure("download", "Too many redirects while downloading ${safeUrl(url)}")
  }

  private fun readErrorDetail(connection: HttpURLConnection): String =
    try {
      connection.errorStream?.bufferedReader()?.use { it.readText().take(200) }.orEmpty()
    } catch (e: IOException) {
      "unable to read error body: ${e.message}"
    }

  private fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    FileInputStream(file).use { input ->
      val buffer = ByteArray(BUFFER_SIZE)
      while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        if (read > 0) digest.update(buffer, 0, read)
      }
    }
    return digest.digest().toHex()
  }

  private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

  private class RangeRejectedException : Exception("HTTP 416 Range Not Satisfiable")

  companion object {
    private const val BUFFER_SIZE = 64 * 1024
    private const val READ_TEXT_BUFFER_BYTES = 4096
    private const val MAX_REDIRECTS = 5
    private const val CONNECT_TIMEOUT_MS = 30_000
    private const val READ_TIMEOUT_MS = 60_000
    private const val PROGRESS_INTERVAL_NS = 150_000_000L
    private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")
    private val CONTENT_RANGE_REGEX = Regex("^bytes (\\d+)-(\\d+)/(\\d+|\\*)$", RegexOption.IGNORE_CASE)

    internal fun normalizeSha256(value: String): String =
      sha256OrNull(value) ?: throw RuntimeFailure("verify", "Invalid SHA-256 checksum: '$value'")

    internal fun sha256OrNull(value: String): String? {
      val normalized = value.trim().lowercase()
      return normalized.takeIf { SHA256_REGEX.matches(it) }
    }

    internal fun parseContentRange(header: String?): ContentRange? {
      if (header == null) return null
      val match = CONTENT_RANGE_REGEX.matchEntire(header.trim()) ?: return null
      val start = match.groupValues[1].toLongOrNull() ?: return null
      val end = match.groupValues[2].toLongOrNull() ?: return null
      val totalText = match.groupValues[3]
      val total = if (totalText == "*") null else totalText.toLongOrNull() ?: return null
      if (start < 0 || end < start) return null
      if (total != null && total <= end) return null
      return ContentRange(start = start, end = end, total = total)
    }

    internal fun parseDownloadUrl(raw: String): URL {
      val parsed = try {
        URL(raw.trim())
      } catch (e: MalformedURLException) {
        throw RuntimeFailure("download", "Invalid download URL: ${e.message}")
      }
      if (!parsed.protocol.equals("https", ignoreCase = true)) {
        throw RuntimeFailure("download", "Only HTTPS downloads are allowed: ${safeUrl(parsed.toString())}")
      }
      if (parsed.host.isNullOrBlank()) {
        throw RuntimeFailure("download", "Download URL is missing a host.")
      }
      if (parsed.userInfo != null) {
        throw RuntimeFailure("download", "Download URL must not contain embedded credentials.")
      }
      return parsed
    }

    fun validateCustomSource(url: String, userSha256: String): CustomSource {
      val parsed = parseDownloadUrl(url)
      val sha = sha256OrNull(userSha256)
        ?: throw RuntimeFailure(
          "download",
          "Custom URL requires a 64-character SHA-256 checksum.",
          "Ask the source for the file's SHA-256 and enter it before downloading.",
        )
      return CustomSource(parsed.toString(), sha)
    }

    private fun safeUrl(raw: String): String {
      val parsed = try {
        URL(raw)
      } catch (e: MalformedURLException) {
        return "<invalid url>"
      }
      val port = if (parsed.port > 0) ":${parsed.port}" else ""
      return "${parsed.protocol}://${parsed.host}$port${parsed.path.orEmpty()}"
    }
  }
}
