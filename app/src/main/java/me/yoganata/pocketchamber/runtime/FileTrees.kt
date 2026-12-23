package me.yoganata.pocketchamber.runtime

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale

object FileTrees {
  fun existsNoFollow(file: File): Boolean =
    Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)

  /**
   * Renames [source] over [target] atomically on the same filesystem. When the filesystem
   * cannot provide an atomic move, falls back to a regular rename while still replacing [target].
   */
  fun moveAtomically(source: File, target: File) {
    try {
      Files.move(
        source.toPath(),
        target.toPath(),
        StandardCopyOption.ATOMIC_MOVE,
        StandardCopyOption.REPLACE_EXISTING,
      )
    } catch (e: AtomicMoveNotSupportedException) {
      Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
  }

  fun deleteTree(root: File) {
    val rootPath = root.toPath()
    if (!Files.exists(rootPath, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
    if (Files.isSymbolicLink(rootPath) || !Files.isDirectory(rootPath, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      Files.deleteIfExists(rootPath)
      return
    }
    Files.walkFileTree(
      rootPath,
      object : SimpleFileVisitor<Path>() {
        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
          Files.deleteIfExists(file)
          return FileVisitResult.CONTINUE
        }

        override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
          if (exc != null) throw exc
          Files.deleteIfExists(dir)
          return FileVisitResult.CONTINUE
        }
      },
    )
  }

  fun sizeBytes(root: File): Long {
    val rootPath = root.toPath()
    if (!Files.exists(rootPath, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return 0L
    if (Files.isSymbolicLink(rootPath) || Files.isRegularFile(rootPath, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      return if (Files.isRegularFile(rootPath, java.nio.file.LinkOption.NOFOLLOW_LINKS)) Files.size(rootPath) else 0L
    }
    var total = 0L
    Files.walkFileTree(
      rootPath,
      object : SimpleFileVisitor<Path>() {
        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
          if (attrs.isRegularFile) total += attrs.size()
          return FileVisitResult.CONTINUE
        }
      },
    )
    return total
  }

  fun clearDirectoryContents(dir: File) {
    if (!dir.isDirectory) return
    val children = dir.listFiles() ?: throw IOException("Unable to list directory: ${dir.absolutePath}")
    children.forEach(::deleteTree)
  }

  fun formatMegabytes(bytes: Long): String =
    String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}
