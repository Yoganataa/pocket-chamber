package me.yoganata.pocketchamber.runtime

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HttpDownloaderPolicyTest {
  @get:Rule
  val temp = TemporaryFolder()

  private val sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

  @Test
  fun validatesCustomHttpsSourceWithSha256() {
    val source = HttpDownloader.validateCustomSource(
      "https://example.com/runtime.tar.xz?token=abc",
      sha.uppercase(),
    )
    assertEquals("https://example.com/runtime.tar.xz?token=abc", source.url)
    assertEquals(sha, source.sha256)
  }

  @Test
  fun rejectsCustomHttpUrl() {
    val failure = assertThrows(RuntimeFailure::class.java) {
      HttpDownloader.validateCustomSource("http://example.com/runtime.tar.xz", sha)
    }
    assertTrue(failure.message.orEmpty().contains("HTTPS"))
  }

  @Test
  fun rejectsCustomUrlWithoutSha256() {
    val missing = assertThrows(RuntimeFailure::class.java) {
      HttpDownloader.validateCustomSource("https://example.com/runtime.tar.xz", "")
    }
    assertEquals("download", missing.step)
    assertTrue(missing.message.orEmpty().contains("SHA-256"))

    val malformed = assertThrows(RuntimeFailure::class.java) {
      HttpDownloader.validateCustomSource("https://example.com/runtime.tar.xz", "abc123")
    }
    assertEquals("download", malformed.step)
  }

  @Test
  fun rejectsCustomUrlWithEmbeddedCredentials() {
    val failure = assertThrows(RuntimeFailure::class.java) {
      HttpDownloader.validateCustomSource("https://user:pass@example.com/runtime.tar.xz", sha)
    }
    assertTrue(failure.message.orEmpty().contains("credentials"))
  }

  @Test
  fun rejectsMalformedCustomUrl() {
    assertThrows(RuntimeFailure::class.java) {
      HttpDownloader.validateCustomSource("not a url", sha)
    }
  }

  @Test
  fun parsesContentRangeVariants() {
    assertEquals(ContentRange(0, 99, 1000), HttpDownloader.parseContentRange("bytes 0-99/1000"))
    assertEquals(ContentRange(100, 199, null), HttpDownloader.parseContentRange("bytes 100-199/*"))
    assertEquals(ContentRange(0, 0, 1), HttpDownloader.parseContentRange("BYTES 0-0/1"))
    assertNull(HttpDownloader.parseContentRange(null))
    assertNull(HttpDownloader.parseContentRange("bytes */1000"))
    assertNull(HttpDownloader.parseContentRange("bytes 100-50/200"))
    assertNull(HttpDownloader.parseContentRange("bytes 0-200/200"))
  }

  @Test
  fun normalizesSha256() {
    assertEquals(sha, HttpDownloader.normalizeSha256(" $sha ".replace('a', 'A')))
    assertThrows(RuntimeFailure::class.java) { HttpDownloader.normalizeSha256("short") }
  }

  @Test
  fun rejectsEmbeddedCredentialsOnAnyDownloadUrl() {
    val failure = assertThrows(RuntimeFailure::class.java) {
      HttpDownloader.parseDownloadUrl("https://token:secret@example.com/runtime.tar.xz")
    }
    assertTrue(failure.message.orEmpty().contains("credentials"))

    val insecure = assertThrows(RuntimeFailure::class.java) {
      HttpDownloader.parseDownloadUrl("http://example.com/runtime.tar.xz")
    }
    assertTrue(insecure.message.orEmpty().contains("HTTPS"))
  }

  @Test
  fun customDownloadRejectsHttpBeforeAnyNetworkOrFileWork() {
    val destination = File(temp.root, "custom-runtime.tar.xz")
    val failure = assertThrows(RuntimeFailure::class.java) {
      runBlocking {
        HttpDownloader().ensureCustomDownloaded(
          url = "http://127.0.0.1:9/runtime.tar.xz",
          userSha256 = sha,
          destination = destination,
          expectedBytes = 0L,
          onBytes = { _, _ -> },
        )
      }
    }
    assertTrue(failure.message.orEmpty().contains("HTTPS"))
    assertFalse(destination.exists())
    assertFalse(File(temp.root, "custom-runtime.tar.xz.part").exists())
  }

  @Test
  fun customDownloadRequiresValidUserSha256BeforeAnyNetworkWork() {
    val destination = File(temp.root, "custom-runtime.tar.xz")
    for (invalid in listOf("", "abc", "z".repeat(64))) {
      val failure = assertThrows(RuntimeFailure::class.java) {
        runBlocking {
          HttpDownloader().ensureCustomDownloaded(
            url = "https://example.invalid/runtime.tar.xz",
            userSha256 = invalid,
            destination = destination,
            expectedBytes = 0L,
            onBytes = { _, _ -> },
          )
        }
      }
      assertEquals("download", failure.step)
      assertTrue(failure.message.orEmpty().contains("SHA-256"))
    }
    assertFalse(destination.exists())
  }
}
