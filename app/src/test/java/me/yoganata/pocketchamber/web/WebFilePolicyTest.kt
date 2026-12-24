package me.yoganata.pocketchamber.web

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebFilePolicyTest {
  @Test
  fun localOriginUsesExactLoopbackPort() {
    assertEquals("http://127.0.0.1:3000", WebFilePolicy.localOrigin(3000))
    assertEquals("http://127.0.0.1:65535", WebFilePolicy.localOrigin(65535))
  }

  @Test
  fun sanitizeFileNameStripsPathsAndControlCharacters() {
    assertEquals("report.pdf", WebFilePolicy.sanitizeFileName("/sdcard/Download/report.pdf"))
    assertEquals("notes.txt", WebFilePolicy.sanitizeFileName("..\\folder\\notes.txt"))
    assertEquals("a\u0000b.txt".replace("\u0000", ""), WebFilePolicy.sanitizeFileName("a\u0000b.txt"))
    assertEquals("download", WebFilePolicy.sanitizeFileName(null))
    assertEquals("download", WebFilePolicy.sanitizeFileName("   "))
    assertEquals("fallback.bin", WebFilePolicy.sanitizeFileName("..", "fallback.bin"))
    assertEquals("fallback.bin", WebFilePolicy.sanitizeFileName(".", "fallback.bin"))
  }

  @Test
  fun sanitizeFileNameTruncatesLongNamesAndKeepsShortExtension() {
    val long = "a".repeat(200) + ".tar.gz"
    val sanitized = WebFilePolicy.sanitizeFileName(long)
    assertEquals(120, sanitized.length)
    assertTrue(sanitized.endsWith(".gz"))

    val shortExtension = "b".repeat(200) + ".txt"
    assertEquals(120, WebFilePolicy.sanitizeFileName(shortExtension).length)
    assertTrue(WebFilePolicy.sanitizeFileName(shortExtension).endsWith(".txt"))

    val longExtension = "c".repeat(200) + "." + "d".repeat(30)
    assertEquals(120, WebFilePolicy.sanitizeFileName(longExtension).length)
  }

  @Test
  fun sanitizeMimeTypeRejectsParametersAndMalformedValues() {
    assertEquals("application/pdf", WebFilePolicy.sanitizeMimeType("Application/PDF; charset=utf-8"))
    assertEquals("image/webp", WebFilePolicy.sanitizeMimeType("image/webp"))
    assertEquals("application/octet-stream", WebFilePolicy.sanitizeMimeType(null))
    assertEquals("application/octet-stream", WebFilePolicy.sanitizeMimeType(""))
    assertEquals("application/octet-stream", WebFilePolicy.sanitizeMimeType("text"))
    assertEquals("application/octet-stream", WebFilePolicy.sanitizeMimeType("text/plain\r\nX-Injected: 1"))
    assertEquals("application/octet-stream", WebFilePolicy.sanitizeMimeType("text/plain extra"))
  }

  @Test
  fun transferIdsOnlyAllowBoundedSafeCharacters() {
    assertTrue(WebFilePolicy.isValidTransferId("transfer-1-abc_2.x"))
    assertTrue(WebFilePolicy.isValidTransferId("x".repeat(128)))
    assertFalse(WebFilePolicy.isValidTransferId(null))
    assertFalse(WebFilePolicy.isValidTransferId(""))
    assertFalse(WebFilePolicy.isValidTransferId("x".repeat(129)))
    assertFalse(WebFilePolicy.isValidTransferId("../escape"))
    assertFalse(WebFilePolicy.isValidTransferId("has space"))
  }

  @Test
  fun uniqueFileAddsNumericSuffixBeforeExtension() {
    val directory = Files.createTempDirectory("web-file-policy").toFile()
    try {
      assertEquals("report.pdf", WebFilePolicy.uniqueFile(directory, "report.pdf").name)
      assertTrue(File(directory, "report.pdf").createNewFile())
      assertEquals("report (1).pdf", WebFilePolicy.uniqueFile(directory, "report.pdf").name)
      assertTrue(File(directory, "report (1).pdf").createNewFile())
      assertEquals("report (2).pdf", WebFilePolicy.uniqueFile(directory, "report.pdf").name)

      assertEquals("README", WebFilePolicy.uniqueFile(directory, "README").name)
      assertTrue(File(directory, "README").createNewFile())
      assertEquals("README (1)", WebFilePolicy.uniqueFile(directory, "README").name)
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun dispositionFileNameReadsQuotedAndEncodedNames() {
    assertEquals(
      "quarterly report.pdf",
      WebFilePolicy.fileNameFromDisposition("attachment; filename=\"quarterly report.pdf\""),
    )
    assertEquals(
      "plain.txt",
      WebFilePolicy.fileNameFromDisposition("attachment; filename=plain.txt"),
    )
    assertEquals(
      "laporan (\u00e9).zip",
      WebFilePolicy.fileNameFromDisposition("attachment; filename*=UTF-8''laporan%20%28%C3%A9%29.zip"),
    )
    assertEquals(
      "a+b.txt",
      WebFilePolicy.fileNameFromDisposition("attachment; filename*=UTF-8''a+b.txt"),
    )
    assertEquals("", WebFilePolicy.fileNameFromDisposition(null))
    assertEquals("", WebFilePolicy.fileNameFromDisposition("attachment"))
  }
}
