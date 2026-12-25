package me.yoganata.pocketchamber.runtime

import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

internal fun readBundledOpenCodeVersion(layout: RuntimeLayout): String? =
  OpenChamberTree.readBundledOpenCodeVersion(layout.appDir)

/** Reads the installed Node.js and bundled OpenCode versions without touching the running server. */
class RuntimeVersionProbe(private val layout: RuntimeLayout) {
  fun nodeVersion(): SemanticVersion? =
    probe(listOf(layout.nodeBinary.absolutePath, "--version"))

  fun openCodeVersion(): SemanticVersion? =
    readBundledOpenCodeVersion(layout)?.let(SemanticVersion::parse)

  private fun probe(command: List<String>): SemanticVersion? {
    if (command.isEmpty() || !File(command.first()).isFile) return null
    val process = try {
      ProcessBuilder(command)
        .directory(layout.homeDir)
        .redirectErrorStream(true)
        .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
        .apply {
          environment().clear()
          environment().putAll(layout.environment())
        }
        .start()
    } catch (e: IOException) {
      return null
    } catch (e: SecurityException) {
      return null
    }
    return try {
      val finished = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)
      if (!finished) {
        process.destroyForcibly()
        process.waitFor(1, TimeUnit.SECONDS)
        return null
      }
      val output = process.inputStream.bufferedReader().use { reader ->
        val text = StringBuilder()
        val buffer = CharArray(256)
        while (text.length < MAX_OUTPUT_CHARS) {
          val read = reader.read(buffer, 0, minOf(buffer.size, MAX_OUTPUT_CHARS - text.length))
          if (read < 0) break
          if (read > 0) text.append(buffer, 0, read)
        }
        text.toString()
      }
      if (process.exitValue() != 0) return null
      SemanticVersion.extract(output)
    } catch (e: InterruptedException) {
      process.destroyForcibly()
      Thread.currentThread().interrupt()
      null
    } catch (e: IOException) {
      null
    }
  }

  companion object {
    private const val TIMEOUT_SECONDS = 5L
    private const val MAX_OUTPUT_CHARS = 512
  }
}
