package me.yoganata.pocketchamber.runtime

import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

object OpenChamberUpdateTestSupport {
  fun generateKeyPair(): KeyPair =
    KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()

  fun publicKeyPem(publicKey: PublicKey): String {
    val encoded = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(publicKey.encoded)
    return "-----BEGIN PUBLIC KEY-----\n$encoded\n-----END PUBLIC KEY-----\n"
  }

  fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  fun packageJson(version: String): String =
    JSONObject().apply {
      put("name", "openchamber-runtime")
      put("private", true)
      put(
        "dependencies",
        JSONObject().apply {
          put("@openchamber/web", version)
        },
      )
    }.toString()

  fun lockfile(version: String): ByteArray =
    JSONObject().apply {
      put("name", "openchamber-runtime")
      put("lockfileVersion", 3)
      put("requires", true)
      put(
        "packages",
        JSONObject().apply {
          put(
            "",
            JSONObject().apply {
              put("name", "openchamber-runtime")
              put(
                "dependencies",
                JSONObject().apply {
                  put("@openchamber/web", version)
                },
              )
            },
          )
          put(
            "node_modules/@openchamber/web",
            JSONObject().apply {
              put("version", version)
            },
          )
        },
      )
    }.toString().toByteArray()

  fun entryJson(
    version: String,
    minNodeVersion: String = "24.14.0",
    url: String = "https://example.com/package-lock-$version.json",
    sha256: String = sha256(lockfile(version)),
    sizeBytes: Long = lockfile(version).size.toLong(),
    packageJson: String = packageJson(version),
    changelog: String = "Changes for $version",
    releaseUrl: String = "https://github.com/Yoganataa/pocket-chamber/releases/tag/v$version",
  ): String =
    JSONObject().apply {
      put("version", version)
      put("minNodeVersion", minNodeVersion)
      put("packageJson", packageJson)
      put(
        "artifact",
        JSONObject().apply {
          put("url", url)
          put("sha256", sha256)
          put("sizeBytes", sizeBytes)
        },
      )
      put("changelog", changelog)
      put("releaseUrl", releaseUrl)
    }.toString()

  fun catalogPayload(vararg entries: String, schema: Int = 1): String =
    JSONObject().apply {
      put("schema", schema)
      put(
        "versions",
        JSONArray().apply {
          entries.forEach { entry -> put(JSONObject(entry)) }
        },
      )
    }.toString()

  fun entry(
    version: String,
    minNodeVersion: String = "24.14.0",
    lockfile: ByteArray = lockfile(version),
    changelog: String = "Changes for $version",
    releaseUrl: String = "https://github.com/Yoganataa/pocket-chamber/releases/tag/v$version",
  ): OpenChamberCatalogEntry =
    OpenChamberCatalogEntry(
      version = version,
      minNodeVersion = minNodeVersion,
      packageJson = packageJson(version),
      artifact = OpenChamberUpdateArtifact(
        url = "https://example.com/package-lock-$version.json",
        sha256 = sha256(lockfile),
        sizeBytes = lockfile.size.toLong(),
      ),
      changelog = changelog,
      releaseUrl = releaseUrl,
    )

  fun envelope(
    payloadJson: String,
    privateKey: PrivateKey,
    format: String = OpenChamberUpdateManifestParser.ENVELOPE_FORMAT,
  ): String {
    val payloadBytes = payloadJson.toByteArray(Charsets.UTF_8)
    val signer = Signature.getInstance("SHA256withECDSA")
    signer.initSign(privateKey)
    signer.update(payloadBytes)
    val signature = signer.sign()
    return JSONObject().apply {
      put("format", format)
      put("payload", Base64.getEncoder().encodeToString(payloadBytes))
      put("signature", Base64.getEncoder().encodeToString(signature))
    }.toString()
  }

  fun hostManifestJson(
    versionCode: Long = 4L,
    versionName: String = "0.3.1",
    url: String = "https://example.com/pocket-chamber-$versionCode.apk",
    sha256: String = "b".repeat(64),
    sizeBytes: Long = 1234L,
    changelog: String = "Changes for $versionName",
    releaseUrl: String = "https://github.com/Yoganataa/pocket-chamber/releases/tag/v$versionName",
  ): String =
    JSONObject().apply {
      put("schema", HostUpdateManifestParser.SCHEMA_VERSION)
      put("versionCode", versionCode)
      put("versionName", versionName)
      put(
        "artifact",
        JSONObject().apply {
          put("url", url)
          put("sha256", sha256)
          put("sizeBytes", sizeBytes)
        },
      )
      put("changelog", changelog)
      put("releaseUrl", releaseUrl)
    }.toString()

  fun hostManifest(
    versionCode: Long = 4L,
    versionName: String = "0.3.1",
    sha256: String = "b".repeat(64),
    sizeBytes: Long = 1234L,
    changelog: String = "Changes for $versionName",
    releaseUrl: String = "https://github.com/Yoganataa/pocket-chamber/releases/tag/v$versionName",
  ): HostUpdateManifest =
    HostUpdateManifest(
      versionCode = versionCode,
      versionName = versionName,
      artifact = HostUpdateArtifact(
        url = "https://example.com/pocket-chamber-$versionCode.apk",
        sha256 = sha256,
        sizeBytes = sizeBytes,
      ),
      changelog = changelog,
      releaseUrl = releaseUrl,
    )

  fun hostEnvelope(
    manifestJson: String = hostManifestJson(),
    privateKey: PrivateKey,
  ): String = envelope(manifestJson, privateKey, HostUpdateManifestParser.ENVELOPE_FORMAT)

  /** Writes a minimal complete OpenChamber tree that passes capability validation. */
  fun writeOpenChamberTree(
    root: File,
    version: String,
    openCodeVersion: String = "2.6.7",
    extraMarker: String = "tree",
  ) {
    val ops = JvmFileSystemOps()
    fun write(relative: String, content: String, mode: Int = 0b110_100_100) {
      val file = File(root, relative)
      val parent = requireNotNull(file.parentFile) { "Path has no parent: $relative" }
      check(parent.mkdirs() || parent.isDirectory) { "Unable to create ${parent.absolutePath}" }
      file.writeText(content)
      ops.chmod(file.absolutePath, mode)
    }
    write(
      "node_modules/@openchamber/web/package.json",
      """{"name":"@openchamber/web","version":"$version","bin":{"openchamber":"build/bin/cli.js"}}""",
    )
    write("node_modules/@openchamber/web/build/bin/cli.js", "cli-$version")
    write("node_modules/@openchamber/web/build/opencode-server/serve.mjs", "serve-$version")
    write(
      "node_modules/@openchamber/web/build/opencode-server/assets/manifest.json",
      """{"version":"$openCodeVersion"}""",
    )
    write(
      "node_modules/@openchamber/web/node_modules/@opencode/pty/package.json",
      """{"name":"@opencode/pty"}""",
    )
    write(
      "node_modules/@opencode/pty-android-arm64/bin/opencode-pty",
      "opencode-pty",
      0b111_101_101,
    )
    write(
      "node_modules/@openchamber/web/node_modules/@lydell/node-pty/package.json",
      """{"name":"@lydell/node-pty"}""",
    )
    write(
      "node_modules/@lydell/node-pty-android-arm64/index.js",
      "module.exports = require('node-pty')",
    )
    write("node_modules/node-pty/package.json", """{"name":"node-pty"}""")
    write("node_modules/node-pty/prebuilds/android-arm64/pty.node", "pty")
    File(root, "tree-$extraMarker.txt").writeText(extraMarker)
  }

  fun readPackageVersion(root: File): String? {
    val text = File(root, "node_modules/@openchamber/web/package.json").takeIf { it.isFile }?.readText()
      ?: return null
    return Regex("\"version\"\\s*:\\s*\"([^\"]+)\"").find(text)?.groupValues?.get(1)
  }
}
