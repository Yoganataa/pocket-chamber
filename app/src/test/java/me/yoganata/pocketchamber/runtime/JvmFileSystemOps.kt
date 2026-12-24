package me.yoganata.pocketchamber.runtime

import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.io.OutputStream
import org.apache.commons.compress.archivers.ArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream

/** Host-JVM implementation used to exercise archive safety without Android native calls. */
class JvmFileSystemOps : FileSystemOps {
  override fun lstatMode(path: String): Int? =
    try {
      Files.getAttribute(Paths.get(path), "unix:mode", java.nio.file.LinkOption.NOFOLLOW_LINKS) as Int
    } catch (e: java.nio.file.NoSuchFileException) {
      null
    } catch (e: java.nio.file.NotDirectoryException) {
      null
    }

  override fun symlink(target: String, linkPath: String) {
    Files.createSymbolicLink(Paths.get(linkPath), Paths.get(target))
  }

  override fun link(existingPath: String, newPath: String) {
    Files.createLink(Paths.get(newPath), Paths.get(existingPath))
  }

  override fun chmod(path: String, mode: Int) {
    Files.setPosixFilePermissions(Paths.get(path), modeToPermissions(mode))
  }

  private fun modeToPermissions(mode: Int): Set<PosixFilePermission> {
    val permissions = HashSet<PosixFilePermission>()
    if (mode and 0b100_000_000 != 0) permissions.add(PosixFilePermission.OWNER_READ)
    if (mode and 0b010_000_000 != 0) permissions.add(PosixFilePermission.OWNER_WRITE)
    if (mode and 0b001_000_000 != 0) permissions.add(PosixFilePermission.OWNER_EXECUTE)
    if (mode and 0b000_100_000 != 0) permissions.add(PosixFilePermission.GROUP_READ)
    if (mode and 0b000_010_000 != 0) permissions.add(PosixFilePermission.GROUP_WRITE)
    if (mode and 0b000_001_000 != 0) permissions.add(PosixFilePermission.GROUP_EXECUTE)
    if (mode and 0b000_000_100 != 0) permissions.add(PosixFilePermission.OTHERS_READ)
    if (mode and 0b000_000_010 != 0) permissions.add(PosixFilePermission.OTHERS_WRITE)
    if (mode and 0b000_000_001 != 0) permissions.add(PosixFilePermission.OTHERS_EXECUTE)
    return permissions
  }
}

sealed interface TarSpec {
  val name: String
  val mode: Int

  data class Regular(
    override val name: String,
    val content: ByteArray,
    override val mode: Int = 0b110_100_100,
    val preserveAbsolutePath: Boolean = false,
  ) : TarSpec

  data class Dir(
    override val name: String,
    override val mode: Int = 0b111_101_101,
  ) : TarSpec

  data class Symlink(
    override val name: String,
    val target: String,
    override val mode: Int = 0b111_111_111,
  ) : TarSpec

  data class Hardlink(
    override val name: String,
    val target: String,
    override val mode: Int = 0b110_100_100,
  ) : TarSpec
}

object DebTestFactory {
  fun writeDeb(file: java.io.File, entries: List<TarSpec>) {
    val data = buildDataTarXz(entries)
    FileOutputStream(file).use { output ->
      output.write("!<arch>\n".toByteArray(Charsets.US_ASCII))
      writeArMember(output, "debian-binary", "2.0\n".toByteArray(Charsets.US_ASCII))
      writeArMember(output, "data.tar.xz", data)
    }
  }

  fun writeTarXz(file: java.io.File, entries: List<TarSpec>) {
    file.writeBytes(buildDataTarXz(entries))
  }

  fun writeTarGz(file: java.io.File, entries: List<TarSpec>) {
    file.writeBytes(buildDataTarGz(entries))
  }

  fun writeRawDeb(file: java.io.File, members: List<Pair<String, ByteArray>>) {
    FileOutputStream(file).use { output ->
      output.write("!<arch>\n".toByteArray(Charsets.US_ASCII))
      for ((name, data) in members) writeArMember(output, name, data)
    }
  }

  private fun buildDataTarXz(entries: List<TarSpec>): ByteArray {
    val compressed = java.io.ByteArrayOutputStream()
    XZCompressorOutputStream(compressed).use { xz -> writeTarEntries(xz, entries) }
    return compressed.toByteArray()
  }

  private fun buildDataTarGz(entries: List<TarSpec>): ByteArray {
    val compressed = java.io.ByteArrayOutputStream()
    GzipCompressorOutputStream(compressed).use { gz -> writeTarEntries(gz, entries) }
    return compressed.toByteArray()
  }

  private fun writeTarEntries(stream: OutputStream, entries: List<TarSpec>) {
    TarArchiveOutputStream(stream).use { tar ->
      tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
      tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
      for (spec in entries) {
        val entry = when (spec) {
          is TarSpec.Regular -> {
            val e = TarArchiveEntry(spec.name, spec.preserveAbsolutePath)
            e.mode = spec.mode
            e.size = spec.content.size.toLong()
            invokePutArchiveEntry(tar, e)
            tar.write(spec.content)
            tar.closeArchiveEntry()
            continue
          }
          is TarSpec.Dir -> {
            val e = TarArchiveEntry(spec.name, TarConstants.LF_DIR)
            e.mode = spec.mode
            e
          }
          is TarSpec.Symlink -> {
            val e = TarArchiveEntry(spec.name, TarConstants.LF_SYMLINK)
            e.linkName = spec.target
            e.mode = spec.mode
            e
          }
          is TarSpec.Hardlink -> {
            val e = TarArchiveEntry(spec.name, TarConstants.LF_LINK)
            e.linkName = spec.target
            e.mode = spec.mode
            e
          }
        }
        invokePutArchiveEntry(tar, entry)
        tar.closeArchiveEntry()
      }
      tar.finish()
    }
  }

  private fun invokePutArchiveEntry(tar: TarArchiveOutputStream, entry: TarArchiveEntry) {
    val method = TarArchiveOutputStream::class.java.getMethod(
      "putArchiveEntry",
      ArchiveEntry::class.java,
    )
    try {
      method.invoke(tar, entry)
    } catch (e: java.lang.reflect.InvocationTargetException) {
      throw e.targetException
    }
  }

  private fun writeArMember(output: java.io.FileOutputStream, name: String, data: ByteArray) {
    val header = ByteArray(60) { ' '.code.toByte() }
    fun put(offset: Int, text: String) {
      val bytes = text.toByteArray(Charsets.US_ASCII)
      bytes.copyInto(header, offset, 0, minOf(bytes.size, header.size - offset))
    }
    put(0, name.take(16))
    put(16, "0")
    put(28, "0")
    put(34, "0")
    put(40, "100644")
    put(48, data.size.toString())
    header[58] = 0x60
    header[59] = '\n'.code.toByte()
    output.write(header)
    output.write(data)
    if (data.size % 2 == 1) output.write('\n'.code)
  }
}
