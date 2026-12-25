package me.yoganata.pocketchamber.runtime

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CustomRuntimeBundleTest {
  @get:Rule
  val temp = TemporaryFolder()

  private val fs = JvmFileSystemOps()

  private fun writeFile(root: File, relative: String, content: String = "x", mode: Int = 0b110_100_100) {
    val file = File(root, relative)
    val parent = requireNotNull(file.parentFile) { "Path has no parent: $relative" }
    assertTrue(parent.mkdirs() || parent.isDirectory)
    file.writeText(content)
    fs.chmod(file.absolutePath, mode)
  }

  private fun validBundle(): File {
    val root = temp.newFolder()
    writeFile(root, "usr/bin/node", "node", 0b111_101_101)
    writeFile(root, "usr/bin/rg", "rg", 0b111_101_101)
    writeFile(root, "usr/bin/dash", "dash", 0b111_101_101)
    Files.createSymbolicLink(File(root, "usr/bin/sh").toPath(), java.nio.file.Path.of("dash"))
    writeFile(root, "usr/lib/node_modules/npm/bin/npm-cli.js", "npm")
    writeFile(root, "usr/lib/libc++_shared.so", "libc++")
    writeFile(root, "usr/etc/tls/cert.pem", "cert")
    writeFile(
      root,
      "openchamber/node_modules/@openchamber/web/package.json",
      """{"name":"@openchamber/web","version":"2.12.0","bin":{"openchamber":"build/bin/cli.js"}}""",
    )
    writeFile(root, "openchamber/node_modules/@openchamber/web/build/bin/cli.js", "cli")
    writeFile(root, "openchamber/node_modules/@openchamber/web/build/opencode-server/serve.mjs", "serve")
    writeFile(
      root,
      "openchamber/node_modules/@openchamber/web/build/opencode-server/assets/manifest.json",
      """{"version":"2.6.6"}""",
    )
    writeFile(root, "openchamber/node_modules/@openchamber/web/node_modules/@opencode/pty/package.json", """{"name":"@opencode/pty"}""")
    writeFile(
      root,
      "openchamber/node_modules/@opencode/pty-android-arm64/bin/opencode-pty",
      "opencode-pty",
      0b111_101_101,
    )
    writeFile(root, "openchamber/node_modules/@openchamber/web/node_modules/@lydell/node-pty/package.json", """{"name":"@lydell/node-pty"}""")
    writeFile(
      root,
      "openchamber/node_modules/@lydell/node-pty-android-arm64/index.js",
      "module.exports = require('node-pty')",
    )
    writeFile(root, "openchamber/node_modules/node-pty/package.json", """{"name":"node-pty"}""")
    writeFile(root, "openchamber/node_modules/node-pty/prebuilds/android-arm64/pty.node", "pty")
    return root
  }

  @Test
  fun acceptsCompleteBundleIncludingSymlinkedSh() {
    val root = validBundle()
    assertTrue(CustomRuntimeBundle.isValid(root))
    CustomRuntimeBundle.validate(root)
  }

  @Test
  fun rejectsMissingOrEmptyRequiredFiles() {
    val missing = validBundle()
    File(missing, "openchamber/node_modules/@openchamber/web/build/bin/cli.js").delete()
    assertFalse(CustomRuntimeBundle.isValid(missing))
    val missingFailure = runCatching { CustomRuntimeBundle.validate(missing) }.exceptionOrNull()
    assertTrue(missingFailure is RuntimeFailure)
    assertEquals("verify", (missingFailure as RuntimeFailure).step)
    assertTrue(missingFailure.message.orEmpty().contains("cli.js"))

    val empty = validBundle()
    File(empty, "usr/etc/tls/cert.pem").writeText("")
    val emptyFailure = runCatching { CustomRuntimeBundle.validate(empty) }.exceptionOrNull()
    assertTrue(emptyFailure is RuntimeFailure)
    assertTrue(emptyFailure!!.message.orEmpty().contains("cert.pem"))
  }

  @Test
  fun rejectsMissingBundledOpenCodeServerOrAdapter() {
    for (relative in listOf(
      "openchamber/node_modules/@openchamber/web/build/opencode-server/serve.mjs",
      "openchamber/node_modules/@openchamber/web/build/opencode-server/assets/manifest.json",
      "openchamber/node_modules/@openchamber/web/node_modules/@opencode/pty/package.json",
      "openchamber/node_modules/@openchamber/web/node_modules/@lydell/node-pty/package.json",
      "openchamber/node_modules/@lydell/node-pty-android-arm64/index.js",
      "openchamber/node_modules/node-pty/package.json",
      "openchamber/node_modules/node-pty/prebuilds/android-arm64/pty.node",
    )) {
      val root = validBundle()
      File(root, relative).delete()
      assertFalse(relative, CustomRuntimeBundle.isValid(root))
      val problem = CustomRuntimeBundle.problem(root).orEmpty()
      val expected = if (relative.contains("/opencode-server/")) {
        "bundled OpenCode server"
      } else {
        relative.removePrefix("openchamber/").substringAfter("@openchamber/web/")
      }
      assertTrue("$relative -> $problem", problem.contains(expected))
    }
  }

  @Test
  fun removesAndRejectsShadowedNestedNodePty() {
    val root = validBundle()
    val shadow = File(root, "openchamber/node_modules/@openchamber/web/node_modules/node-pty")
    assertTrue(shadow.mkdirs() || shadow.isDirectory)
    writeFile(shadow, "package.json", """{"name":"node-pty"}""")

    assertFalse(CustomRuntimeBundle.isValid(root))
    assertTrue(
      CustomRuntimeBundle.problem(root).orEmpty().contains(
        "node_modules/@openchamber/web/node_modules/node-pty",
      ),
    )

    CustomRuntimeBundle.removeShadowedNodePty(File(root, "openchamber"))

    assertFalse(shadow.exists())
    assertTrue(CustomRuntimeBundle.isValid(root))
  }

  @Test
  fun requiresExecutableNodeShAndOpenCodePty() {
    for (relative in listOf(
      "usr/bin/node",
      "usr/bin/rg",
      "usr/bin/sh",
      "openchamber/node_modules/@opencode/pty-android-arm64/bin/opencode-pty",
    )) {
      val root = validBundle()
      val file = File(root, relative)
      // chmod follows symlinks for usr/bin/sh, updating the dash target.
      fs.chmod(file.absolutePath, 0b110_100_100)
      assertFalse("$relative should require execute", CustomRuntimeBundle.isValid(root))
      val failure = runCatching { CustomRuntimeBundle.validate(root) }.exceptionOrNull()
      assertTrue(failure is RuntimeFailure)
      assertTrue(failure!!.message.orEmpty().contains("not executable"))
    }
  }

  @Test
  fun rejectsSymlinkedTopLevelDirectories() {
    val usrLink = validBundle()
    val usrReal = File(usrLink, "usr-real")
    assertTrue(File(usrLink, "usr").renameTo(usrReal))
    Files.createSymbolicLink(File(usrLink, "usr").toPath(), usrReal.toPath())
    assertFalse(CustomRuntimeBundle.isValid(usrLink))
    assertTrue(CustomRuntimeBundle.problem(usrLink).orEmpty().contains("usr/"))

    val appLink = validBundle()
    val appReal = File(appLink, "openchamber-real")
    assertTrue(File(appLink, "openchamber").renameTo(appReal))
    Files.createSymbolicLink(File(appLink, "openchamber").toPath(), appReal.toPath())
    assertFalse(CustomRuntimeBundle.isValid(appLink))
    assertTrue(CustomRuntimeBundle.problem(appLink).orEmpty().contains("openchamber/"))
  }

  @Test
  fun rejectsRequiredFileSymlinkEscapingRuntimeRoot() {
    val root = validBundle()
    val outside = temp.newFile("outside.pem").apply { writeText("outside") }
    val cert = File(root, "usr/etc/tls/cert.pem")
    assertTrue(cert.delete())
    Files.createSymbolicLink(cert.toPath(), outside.toPath())
    assertFalse(CustomRuntimeBundle.isValid(root))
    val failure = runCatching { CustomRuntimeBundle.validate(root) }.exceptionOrNull()
    assertTrue(failure is RuntimeFailure)
    assertTrue(failure!!.message.orEmpty().contains("escapes runtime root"))
  }

  @Test
  fun extractsAndValidatesSyntheticBundleEndToEnd() {
    val root = temp.newFolder("extracted")
    val entries = listOf(
      TarSpec.Dir("usr/"),
      TarSpec.Dir("usr/bin/"),
      TarSpec.Regular("usr/bin/node", "node".toByteArray(), 0b111_101_101),
      TarSpec.Regular("usr/bin/rg", "rg".toByteArray(), 0b111_101_101),
      TarSpec.Regular("usr/bin/dash", "dash".toByteArray(), 0b111_101_101),
      TarSpec.Symlink("usr/bin/sh", "dash"), // relative to usr/bin, resolves to usr/bin/dash
      TarSpec.Regular("usr/lib/node_modules/npm/bin/npm-cli.js", "npm".toByteArray()),
      TarSpec.Regular("usr/lib/libc++_shared.so", "libc++".toByteArray()),
      TarSpec.Regular("usr/etc/tls/cert.pem", "cert".toByteArray()),
      TarSpec.Regular(
        "openchamber/node_modules/@openchamber/web/package.json",
        """{"name":"@openchamber/web","version":"2.12.0","bin":{"openchamber":"build/bin/cli.js"}}""".toByteArray(),
      ),
      TarSpec.Regular("openchamber/node_modules/@openchamber/web/build/cli.js".replace("build/cli.js", "build/bin/cli.js"), "cli".toByteArray()),
      TarSpec.Regular("openchamber/node_modules/@openchamber/web/build/opencode-server/serve.mjs", "serve".toByteArray()),
      TarSpec.Regular(
        "openchamber/node_modules/@openchamber/web/build/opencode-server/assets/manifest.json",
        """{"version":"2.6.6"}""".toByteArray(),
      ),
      TarSpec.Regular("openchamber/node_modules/@openchamber/web/node_modules/@opencode/pty/package.json", """{"name":"@opencode/pty"}""".toByteArray()),
      TarSpec.Regular(
        "openchamber/node_modules/@opencode/pty-android-arm64/bin/opencode-pty",
        "opencode-pty".toByteArray(),
        0b111_101_101,
      ),
      TarSpec.Regular("openchamber/node_modules/@openchamber/web/node_modules/@lydell/node-pty/package.json", """{"name":"@lydell/node-pty"}""".toByteArray()),
      TarSpec.Regular(
        "openchamber/node_modules/@lydell/node-pty-android-arm64/index.js",
        "module.exports = require('node-pty')".toByteArray(),
      ),
      TarSpec.Regular("openchamber/node_modules/node-pty/package.json", """{"name":"node-pty"}""".toByteArray()),
      TarSpec.Regular("openchamber/node_modules/node-pty/prebuilds/android-arm64/pty.node", "pty".toByteArray()),
    )
    val archive = temp.newFile("synthetic.tar.xz").also { DebTestFactory.writeTarXz(it, entries) }
    val stats = runBlocking { RuntimeBundleExtractor(JvmFileSystemOps()).extract(archive, root) }
    assertEquals(19, stats.entries)
    assertTrue(CustomRuntimeBundle.isValid(root))
  }
}
