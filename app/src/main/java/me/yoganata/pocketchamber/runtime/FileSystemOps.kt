package me.yoganata.pocketchamber.runtime

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants

interface FileSystemOps {
  /** Returns st_mode for the path without following symlinks, or null if it does not exist. */
  fun lstatMode(path: String): Int?

  fun symlink(target: String, linkPath: String)

  fun link(existingPath: String, newPath: String)

  fun chmod(path: String, mode: Int)
}

class BionicFileSystemOps : FileSystemOps {
  override fun lstatMode(path: String): Int? =
    try {
      Os.lstat(path).st_mode
    } catch (e: ErrnoException) {
      if (e.errno == OsConstants.ENOENT || e.errno == OsConstants.ENOTDIR) {
        null
      } else {
        throw RuntimeFailure("extract", "lstat failed for $path: ${e.message}", cause = e)
      }
    }

  override fun symlink(target: String, linkPath: String) {
    try {
      Os.symlink(target, linkPath)
    } catch (e: ErrnoException) {
      throw RuntimeFailure("extract", "symlink failed for $linkPath -> $target: ${e.message}", cause = e)
    }
  }

  override fun link(existingPath: String, newPath: String) {
    try {
      Os.link(existingPath, newPath)
    } catch (e: ErrnoException) {
      throw RuntimeFailure("extract", "hardlink failed for $newPath: ${e.message}", cause = e)
    }
  }

  override fun chmod(path: String, mode: Int) {
    try {
      Os.chmod(path, mode)
    } catch (e: ErrnoException) {
      throw RuntimeFailure("extract", "chmod failed for $path: ${e.message}", cause = e)
    }
  }
}
