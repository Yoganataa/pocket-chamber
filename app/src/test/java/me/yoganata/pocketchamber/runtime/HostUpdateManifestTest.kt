package me.yoganata.pocketchamber.runtime

import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HostUpdateManifestTest {
  private val keys = OpenChamberUpdateTestSupport.generateKeyPair()
  private val publicKeyPem = OpenChamberUpdateTestSupport.publicKeyPem(keys.public)

  private fun parsePayload(json: String): HostUpdateManifest =
    HostUpdateManifestParser.parsePayload(json.toByteArray(Charsets.UTF_8))

  private fun payload(
    versionCode: Long = 4L,
    versionName: String = "0.3.1",
    url: String = "https://example.com/pocket-chamber-4.apk",
    sha256: String = "b".repeat(64),
    sizeBytes: Long = 1234L,
    changelog: String = "Changes for 0.3.1",
    releaseUrl: String = "https://github.com/Yoganataa/pocket-chamber/releases/tag/v0.3.1",
  ): String =
    JSONObject().apply {
      put("schema", 1)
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

  @Test
  fun parsesSignedHostUpdateManifest() {
    val manifestJson = payload()
    val manifest = HostUpdateManifestParser.parseVerifiedEnvelope(
      OpenChamberUpdateTestSupport.hostEnvelope(manifestJson, keys.private),
      publicKeyPem,
    )
    assertEquals(4L, manifest.versionCode)
    assertEquals("0.3.1", manifest.versionName)
    assertEquals("https://example.com/pocket-chamber-4.apk", manifest.artifact.url)
    assertEquals("b".repeat(64), manifest.artifact.sha256)
    assertEquals(1234L, manifest.artifact.sizeBytes)
    assertEquals("Changes for 0.3.1", manifest.changelog)
    assertEquals(
      "https://github.com/Yoganataa/pocket-chamber/releases/tag/v0.3.1",
      manifest.releaseUrl,
    )
  }

  @Test
  fun rejectsTamperedPayloadSignatureWrongKeyAndWrongFormat() {
    val manifestJson = payload()
    val envelope = OpenChamberUpdateTestSupport.hostEnvelope(manifestJson, keys.private)
    val parsed = JSONObject(envelope)

    val tamperedPayload = JSONObject(envelope).apply {
      put(
        "payload",
        Base64.getEncoder().encodeToString(manifestJson.replace("0.3.1", "0.3.2").toByteArray()),
      )
    }.toString()
    val payloadFailure = assertThrows(RuntimeFailure::class.java) {
      HostUpdateManifestParser.parseVerifiedEnvelope(tamperedPayload, publicKeyPem)
    }
    assertEquals("verify", payloadFailure.step)
    assertTrue(payloadFailure.message.orEmpty().contains("signature"))

    val signature = Base64.getDecoder().decode(parsed.getString("signature"))
    signature[0] = (signature[0].toInt() xor 0xFF).toByte()
    parsed.put("signature", Base64.getEncoder().encodeToString(signature))
    val signatureFailure = assertThrows(RuntimeFailure::class.java) {
      HostUpdateManifestParser.parseVerifiedEnvelope(parsed.toString(), publicKeyPem)
    }
    assertEquals("verify", signatureFailure.step)

    val otherKey = OpenChamberUpdateTestSupport.generateKeyPair()
    assertThrows(RuntimeFailure::class.java) {
      HostUpdateManifestParser.parseVerifiedEnvelope(
        OpenChamberUpdateTestSupport.hostEnvelope(manifestJson, otherKey.private),
        publicKeyPem,
      )
    }

    val wrongFormat = JSONObject(envelope).put("format", "pocket-chamber-openchamber-update").toString()
    assertThrows(RuntimeFailure::class.java) {
      HostUpdateManifestParser.parseVerifiedEnvelope(wrongFormat, publicKeyPem)
    }
    assertThrows(RuntimeFailure::class.java) {
      HostUpdateManifestParser.parseVerifiedEnvelope(
        "x".repeat(SignedUpdateEnvelope.MAX_ENVELOPE_BYTES + 1),
        publicKeyPem,
      )
    }
  }

  @Test
  fun rejectsInvalidHostManifestFields() {
    fun mutate(block: JSONObject.() -> Unit): String =
      JSONObject(payload()).apply(block).toString()

    fun artifact(block: JSONObject.() -> Unit): String =
      JSONObject(payload()).apply {
        val value = getJSONObject("artifact")
        value.block()
        put("artifact", value)
      }.toString()

    val cases = listOf(
      mutate { put("schema", 2) },
      mutate { put("schema", "1") },
      mutate { remove("versionCode") },
      mutate { put("versionCode", 0) },
      mutate { put("versionCode", -1) },
      mutate { put("versionCode", HostUpdateManifestParser.MAX_VERSION_CODE + 1) },
      mutate { put("versionCode", 4.5) },
      mutate { put("versionCode", "4") },
      mutate { remove("versionName") },
      mutate { put("versionName", "") },
      mutate { put("versionName", " 0.3.1") },
      mutate { put("versionName", "0.3.1 ") },
      mutate { put("versionName", "0.3.1 beta") },
      mutate { put("versionName", "0.3.1\nnext") },
      mutate { put("versionName", "a".repeat(HostUpdateManifestParser.MAX_VERSION_NAME_CHARS + 1)) },
      mutate { put("versionName", 4) },
      mutate { remove("artifact") },
      artifact { remove("url") },
      artifact { put("url", "") },
      artifact { put("url", "http://example.com/app.apk") },
      artifact { put("url", "https://user:pass@example.com/app.apk") },
      artifact { put("url", "https://example.com/" + "a".repeat(HostUpdateManifestParser.MAX_ARTIFACT_URL_CHARS)) },
      artifact { remove("sha256") },
      artifact { put("sha256", "short") },
      artifact { put("sha256", "g".repeat(64)) },
      artifact { remove("sizeBytes") },
      artifact { put("sizeBytes", 0) },
      artifact { put("sizeBytes", -1) },
      artifact { put("sizeBytes", HostUpdateManifestParser.MAX_ARTIFACT_BYTES + 1) },
      artifact { put("sizeBytes", 4.5) },
      artifact { put("sizeBytes", "4") },
      mutate { remove("changelog") },
      mutate { put("changelog", "") },
      mutate { put("changelog", "   ") },
      mutate { put("changelog", "x".repeat(HostUpdateManifestParser.MAX_CHANGELOG_CHARS + 1)) },
      mutate { put("changelog", "bad\u0000text") },
      mutate { put("changelog", 4) },
      mutate { remove("releaseUrl") },
      mutate { put("releaseUrl", "http://example.com/release") },
      mutate { put("releaseUrl", "https://example.com/" + "a".repeat(HostUpdateManifestParser.MAX_RELEASE_URL_CHARS)) },
      mutate { put("releaseUrl", 4) },
    )
    for (case in cases) {
      val failure = assertThrows(RuntimeFailure::class.java) { parsePayload(case) }
      assertEquals("verify", failure.step)
    }
    val notJson = assertThrows(RuntimeFailure::class.java) {
      parsePayload("not json")
    }
    assertEquals("verify", notJson.step)

    // Extra fields are ignored as with the OpenChamber catalog parser.
    val withExtraField = JSONObject(payload()).apply {
      put("notes", "extra")
      put("tags", JSONArray().put("release"))
    }.toString()
    assertEquals("0.3.1", parsePayload(withExtraField).versionName)
  }
}
