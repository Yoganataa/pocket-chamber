package me.yoganata.pocketchamber.runtime

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimePathRelocatorTest {
  @Test
  fun replacesEveryPrefixOccurrence() {
    val source = "import '/data/data/com.termux/files/usr/a.js' // /data/data/com.termux/files/usr".toByteArray()
    val target = "/data/data/com.termux/files/usr".toByteArray()
    val replacement = "/data/user/0/app/files/runtime/usr".toByteArray()
    val result = RuntimePathRelocator.replaceBytes(source, target, replacement)
    assertEquals(
      "import '/data/user/0/app/files/runtime/usr/a.js' // /data/user/0/app/files/runtime/usr",
      result?.toString(Charsets.UTF_8),
    )
  }

  @Test
  fun returnsNullWhenPrefixIsAbsent() {
    assertNull(
      RuntimePathRelocator.replaceBytes(
        "no prefix here".toByteArray(),
        "/data/data/com.termux/files/usr".toByteArray(),
        "/tmp/usr".toByteArray(),
      ),
    )
  }

  @Test
  fun preservesBytesAroundReplacement() {
    val source = byteArrayOf(1, 2, 3, 4, 5)
    assertArrayEquals(source, RuntimePathRelocator.replaceBytes(source, byteArrayOf(9), byteArrayOf(7)) ?: source)
  }

  @Test
  fun selectsRuntimeTextFilesOnly() {
    assertTrue(RuntimePathRelocator.shouldPatch("lib/opencode/index.js"))
    assertTrue(RuntimePathRelocator.shouldPatch("lib/opencode/bunfig.toml"))
    assertTrue(RuntimePathRelocator.shouldPatch("lib/node_modules/npm/bin/npm-cli.js"))
    assertTrue(RuntimePathRelocator.shouldPatch("bin/opencode"))
    assertTrue(RuntimePathRelocator.shouldPatch("libexec/git-core/git-submodule"))
    assertTrue(RuntimePathRelocator.shouldPatch("share/foo/script.sh"))
    assertTrue(RuntimePathRelocator.shouldPatch("bin/node"))
    assertFalse(RuntimePathRelocator.shouldPatch("lib/libc++_shared.so"))
    assertFalse(RuntimePathRelocator.shouldPatch("lib/libicu.so.79.1"))
  }
}
