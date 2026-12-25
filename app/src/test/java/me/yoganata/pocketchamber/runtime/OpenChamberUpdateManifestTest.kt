package me.yoganata.pocketchamber.runtime

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OpenChamberUpdateManifestTest {
  private val keys = OpenChamberUpdateTestSupport.generateKeyPair()
  private val publicKeyPem = OpenChamberUpdateTestSupport.publicKeyPem(keys.public)

  private fun parsePayload(json: String): OpenChamberUpdateCatalog =
    OpenChamberUpdateManifestParser.parsePayload(json.toByteArray(Charsets.UTF_8))

  private fun catalogPayload(
    version: String = "2.12.0",
    minNode: String? = "24.14.0",
    url: String = "https://example.com/package-lock.json",
    sha: String = "a".repeat(64),
    size: Long = 1234L,
    packageJson: String? = OpenChamberUpdateTestSupport.packageJson(version),
    changelog: String? = "Changes for $version",
    releaseUrl: String? = "https://github.com/Yoganataa/pocket-chamber/releases/tag/v$version",
  ): String {
    val entry = JSONObject(OpenChamberUpdateTestSupport.entryJson(version, minNode ?: "24.14.0", url, sha, size, packageJson ?: "null", changelog ?: "x", releaseUrl ?: "https://example.com/release"))
    if (minNode == null) entry.remove("minNodeVersion")
    if (packageJson == null) entry.remove("packageJson")
    if (changelog == null) entry.remove("changelog")
    if (releaseUrl == null) entry.remove("releaseUrl")
    return JSONObject().apply {
      put("schema", 1)
      put("versions", JSONArray().put(entry))
    }.toString()
  }

  @Test
  fun parsesSignedVersionCatalogAndOrdersNewestFirst() {
    val payload = OpenChamberUpdateTestSupport.catalogPayload(
      OpenChamberUpdateTestSupport.entryJson("2.11.2"),
      OpenChamberUpdateTestSupport.entryJson("2.13.0"),
      OpenChamberUpdateTestSupport.entryJson("2.12.0"),
    )
    val catalog = OpenChamberUpdateManifestParser.parseVerifiedEnvelope(
      OpenChamberUpdateTestSupport.envelope(payload, keys.private),
      publicKeyPem,
    )
    assertEquals(1, catalog.schema)
    assertEquals(listOf("2.13.0", "2.12.0", "2.11.2"), catalog.versionsNewestFirst().map { it.version })
    assertEquals("2.13.0", catalog.latest()!!.version)
    assertEquals("2.12.0", catalog.find("v2.12.0")!!.version)
    assertEquals(listOf("2.13.0", "2.12.0"), catalog.newerThan("2.11.2").map { it.version })
    val entry = catalog.latest()!!
    assertEquals("24.14.0", entry.minNodeVersion)
    assertEquals("https://example.com/package-lock-2.13.0.json", entry.artifact.url)
    assertEquals("Changes for 2.13.0", entry.changelog)
    assertEquals("https://github.com/Yoganataa/pocket-chamber/releases/tag/v2.13.0", entry.releaseUrl)
    assertEquals(
      "2.13.0",
      JSONObject(entry.packageJson).getJSONObject("dependencies").getString("@openchamber/web"),
    )
  }

  @Test
  fun rejectsTamperedPayloadOrSignatureAndWrongKey() {
    val payload = catalogPayload()
    val envelope = OpenChamberUpdateTestSupport.envelope(payload, keys.private)
    val parsed = JSONObject(envelope)
    val tamperedPayload = JSONObject(envelope).apply {
      put(
        "payload",
        Base64.getEncoder().encodeToString(payload.replace("2.12.0", "2.13.0").toByteArray()),
      )
    }.toString()
    val payloadFailure = assertThrows(RuntimeFailure::class.java) {
      OpenChamberUpdateManifestParser.parseVerifiedEnvelope(tamperedPayload, publicKeyPem)
    }
    assertEquals("verify", payloadFailure.step)
    assertTrue(payloadFailure.message.orEmpty().contains("signature"))

    val signature = Base64.getDecoder().decode(parsed.getString("signature"))
    signature[0] = (signature[0].toInt() xor 0xFF).toByte()
    parsed.put("signature", Base64.getEncoder().encodeToString(signature))
    val signatureFailure = assertThrows(RuntimeFailure::class.java) {
      OpenChamberUpdateManifestParser.parseVerifiedEnvelope(parsed.toString(), publicKeyPem)
    }
    assertEquals("verify", signatureFailure.step)

    val otherKey = OpenChamberUpdateTestSupport.generateKeyPair()
    val wrongKeyEnvelope = OpenChamberUpdateTestSupport.envelope(payload, otherKey.private)
    assertThrows(RuntimeFailure::class.java) {
      OpenChamberUpdateManifestParser.parseVerifiedEnvelope(wrongKeyEnvelope, publicKeyPem)
    }
  }

  @Test
  fun rejectsInvalidCatalogEntries() {
    val hash = "a".repeat(64)
    val cases = listOf(
      catalogPayload(url = "http://example.com/package-lock.json"),
      catalogPayload(sha = "short"),
      catalogPayload(size = 0L),
      catalogPayload(size = OpenChamberUpdateManifestParser.MAX_ARTIFACT_BYTES + 1),
      catalogPayload(minNode = null),
      catalogPayload(packageJson = null),
      catalogPayload(packageJson = "\"not an object\""),
      catalogPayload(packageJson = OpenChamberUpdateTestSupport.packageJson("2.11.2")),
      catalogPayload(changelog = null),
      catalogPayload(changelog = "   "),
      catalogPayload(changelog = "x".repeat(OpenChamberUpdateManifestParser.MAX_CHANGELOG_CHARS + 1)),
      catalogPayload(changelog = "bad\u0000text"),
      catalogPayload(releaseUrl = null),
      catalogPayload(releaseUrl = "http://github.com/release"),
      catalogPayload(version = "v2.12.0"),
      catalogPayload(version = "2.12.0-beta.1"),
      catalogPayload()
        .let { JSONObject(it) }
        .apply { put("versions", JSONArray()) }
        .toString(),
      run {
        val json = JSONObject(catalogPayload())
        val duplicate = JSONObject(json.getJSONArray("versions").getJSONObject(0).toString())
        json.getJSONArray("versions").put(duplicate)
        json.toString()
      },
      JSONObject(catalogPayload()).put("schema", 2).toString(),
      run {
        val json = JSONObject(catalogPayload())
        val versions = JSONArray()
        for (major in 0 until OpenChamberUpdateManifestParser.MAX_VERSIONS + 1) {
          versions.put(JSONObject(OpenChamberUpdateTestSupport.entryJson("1.0.$major")))
        }
        json.put("versions", versions)
        json.toString()
      },
    )
    for (payload in cases) {
      val failure = assertThrows(RuntimeFailure::class.java) { parsePayload(payload) }
      assertEquals("verify", failure.step)
    }
    assertTrue(hash.isNotEmpty())
  }

  @Test
  fun rejectsWrongEnvelopeFormatAndOversizedEnvelope() {
    val payload = catalogPayload()
    val envelope = OpenChamberUpdateTestSupport.envelope(payload, keys.private)
    val wrongFormat = JSONObject(envelope).put("format", "something-else").toString()
    assertThrows(RuntimeFailure::class.java) {
      OpenChamberUpdateManifestParser.parseVerifiedEnvelope(wrongFormat, publicKeyPem)
    }
    assertThrows(RuntimeFailure::class.java) {
      OpenChamberUpdateManifestParser.parseVerifiedEnvelope(
        "x".repeat(OpenChamberUpdateManifestParser.MAX_ENVELOPE_BYTES + 1),
        publicKeyPem,
      )
    }
    val missingSignature = JSONObject(envelope).remove("signature").let { JSONObject(envelope).put("signature", " ").toString() }
    assertThrows(RuntimeFailure::class.java) {
      OpenChamberUpdateManifestParser.parseVerifiedEnvelope(missingSignature, publicKeyPem)
    }
    assertThrows(RuntimeFailure::class.java) {
      OpenChamberUpdateManifestParser.parseVerifiedEnvelope("not json", publicKeyPem)
    }
  }

  @Test
  fun comparesAndExtractsSemanticVersions() {
    assertTrue(SemanticVersion.parse("2.12.0")!! > SemanticVersion.parse("2.11.2")!!)
    assertTrue(SemanticVersion.parse("2.12.0-beta.2")!! < SemanticVersion.parse("2.12.0")!!)
    assertTrue(SemanticVersion.parse("2.12.0-beta.10")!! > SemanticVersion.parse("2.12.0-beta.2")!!)
    assertEquals(SemanticVersion.parse("24.24.0"), SemanticVersion.extract("v24.24.0\n"))
    assertEquals(SemanticVersion.parse("2.6.7"), SemanticVersion.extract("opencode 2.6.7\n"))
    assertTrue(SemanticVersion.parse("2.12.0")!!.isStable)
    assertTrue(!SemanticVersion.parse("2.12.0-beta.1")!!.isStable)
    assertNull(SemanticVersion.parse("not-a-version"))
    assertNull(SemanticVersion.parse("2.12"))
  }
}
