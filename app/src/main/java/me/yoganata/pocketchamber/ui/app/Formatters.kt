package me.yoganata.pocketchamber.ui.app

import java.util.Locale
import me.yoganata.pocketchamber.runtime.FileTrees

fun formatProjectSize(bytes: Long): String {
  val safe = bytes.coerceAtLeast(0L)
  return when {
    safe < 1024L -> "$safe B"
    safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
    else -> FileTrees.formatMegabytes(safe)
  }
}

fun fileCountLabel(count: Int): String =
  if (count == 1) "1 file" else "$count files"

fun symbolicLinkCountLabel(count: Int): String =
  if (count == 1) "1 symbolic link" else "$count symbolic links"

fun exportFileName(projectName: String): String {
  val cleaned = buildString {
    for (ch in projectName) {
      append(
        when {
          ch in "/\\:*?\"<>|" || ch.code < 32 -> '_'
          else -> ch
        },
      )
    }
  }.trim().trim('.').trim()
  return "${cleaned.ifBlank { "project" }}.zip"
}
