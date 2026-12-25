package me.yoganata.pocketchamber.runtime

import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

data class OpenChamberUpdateArtifact(
  val url: String,
  val sha256: String,
  val sizeBytes: Long,
)

data class OpenChamberCatalogEntry(
  val version: String,
  val minNodeVersion: String,
  val packageJson: String,
  val artifact: OpenChamberUpdateArtifact,
  val changelog: String,
  val releaseUrl: String,
) {
  val semanticVersion: SemanticVersion
    get() = SemanticVersion.parse(version) ?: error("Unvalidated version $version")
}

data class OpenChamberUpdateCatalog(
  val schema: Int,
  val versions: List<OpenChamberCatalogEntry>,
) {
  /** Stable entries ordered from newest to oldest. */
  fun versionsNewestFirst(): List<OpenChamberCatalogEntry> =
    versions.sortedWith { left, right -> right.semanticVersion.compareTo(left.semanticVersion) }

  fun latest(): OpenChamberCatalogEntry? = versionsNewestFirst().firstOrNull()

  fun find(version: String): OpenChamberCatalogEntry? {
    val target = SemanticVersion.parse(version) ?: return null
    return versions.firstOrNull { it.semanticVersion == target }
  }

  fun newerThan(version: String): List<OpenChamberCatalogEntry> {
    val installed = SemanticVersion.parse(version) ?: return versionsNewestFirst()
    return versionsNewestFirst().filter { it.semanticVersion > installed }
  }
}

/** Semantic version parsing and comparison for update catalogs and runtime version probes. */
data class SemanticVersion(
  val major: Int,
  val minor: Int,
  val patch: Int,
  val prerelease: List<String> = emptyList(),
) : Comparable<SemanticVersion> {
  override fun compareTo(other: SemanticVersion): Int {
    compareValues(major, other.major).let { if (it != 0) return it }
    compareValues(minor, other.minor).let { if (it != 0) return it }
    compareValues(patch, other.patch).let { if (it != 0) return it }
    if (prerelease.isEmpty() && other.prerelease.isEmpty()) return 0
    if (prerelease.isEmpty()) return 1
    if (other.prerelease.isEmpty()) return -1
    val shared = minOf(prerelease.size, other.prerelease.size)
    for (index in 0 until shared) {
      val left = prerelease[index]
      val right = other.prerelease[index]
      if (left == right) continue
      val leftNumber = left.toIntOrNull()
      val rightNumber = right.toIntOrNull()
      return when {
        leftNumber != null && rightNumber != null -> leftNumber.compareTo(rightNumber)
        leftNumber != null -> -1
        rightNumber != null -> 1
        else -> left.compareTo(right)
      }
    }
    return prerelease.size.compareTo(other.prerelease.size)
  }

  val isStable: Boolean
    get() = prerelease.isEmpty()

  override fun toString(): String =
    "$major.$minor.$patch" + if (prerelease.isEmpty()) "" else "-${prerelease.joinToString(".")}"

  companion object {
    private val STRICT =
      Regex("^[vV]?(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)(?:-([0-9A-Za-z.-]+))?(?:\\+[0-9A-Za-z.-]+)?$")
    private val EMBEDDED = Regex("(?<![0-9A-Za-z.])[vV]?(\\d+\\.\\d+\\.\\d+(?:-[0-9A-Za-z.-]+)?)")

    fun parse(raw: String): SemanticVersion? {
      val match = STRICT.matchEntire(raw.trim()) ?: return null
      val prerelease = match.groupValues[4]
        .takeIf { it.isNotBlank() }
        ?.split('.')
        ?.also { identifiers ->
          if (identifiers.any { it.isEmpty() || (it.length > 1 && it.startsWith('0') && it.all(Char::isDigit)) }) {
            return null
          }
        }
        .orEmpty()
      return SemanticVersion(
        major = match.groupValues[1].toIntOrNull() ?: return null,
        minor = match.groupValues[2].toIntOrNull() ?: return null,
        patch = match.groupValues[3].toIntOrNull() ?: return null,
        prerelease = prerelease,
      )
    }

    /** Reads the first semantic version printed by a CLI such as `node --version` or `opencode --version`. */
    fun extract(text: String): SemanticVersion? {
      val match = EMBEDDED.find(text) ?: return null
      return parse(match.groupValues[1])
    }
  }
}

/**
 * Parses the detached-signature envelope used for the signed OpenChamber stable version catalog.
 *
 * The envelope stores the exact signed payload bytes as base64, plus an ECDSA P-256
 * SHA-256 signature over those bytes. The payload is parsed only after signature verification.
 */
object OpenChamberUpdateManifestParser {
  const val ENVELOPE_FORMAT = "pocket-chamber-openchamber-update"
  const val MAX_ENVELOPE_BYTES = 128 * 1024
  const val MAX_PAYLOAD_BYTES = 64 * 1024
  const val MAX_SIGNATURE_BYTES = 512
  const val MAX_ARTIFACT_BYTES = 2L * 1024L * 1024L * 1024L
  const val MAX_CHANGELOG_CHARS = 8_000
  const val MAX_RELEASE_URL_CHARS = 2_048
  const val MAX_VERSIONS = 20
  const val MAX_PACKAGE_JSON_CHARS = 8_192
  const val PACKAGE_NAME = "@openchamber/web"
  const val SCHEMA_VERSION = 1

  fun parseVerifiedEnvelope(envelopeJson: String, publicKeyPem: String): OpenChamberUpdateCatalog {
    val envelopeBytes = envelopeJson.toByteArray(Charsets.UTF_8)
    if (envelopeBytes.size > MAX_ENVELOPE_BYTES) {
      throw failure("Update catalog envelope is too large (${envelopeBytes.size} bytes).")
    }
    val envelope = try {
      JSONObject(envelopeJson)
    } catch (e: JSONException) {
      throw failure("Update catalog envelope is not valid JSON: ${e.message}", e)
    }
    if (envelope.optString("format") != ENVELOPE_FORMAT) {
      throw failure("Unsupported update catalog envelope format.")
    }
    val payloadText = envelope.optString("payload")
    val signatureText = envelope.optString("signature")
    if (payloadText.isBlank() || signatureText.isBlank()) {
      throw failure("Update catalog envelope is missing payload or signature.")
    }
    val payload = decodeBase64(payloadText, "payload")
    val signature = decodeBase64(signatureText, "signature")
    if (payload.isEmpty() || payload.size > MAX_PAYLOAD_BYTES) {
      throw failure("Update catalog payload has an invalid size (${payload.size} bytes).")
    }
    if (signature.isEmpty() || signature.size > MAX_SIGNATURE_BYTES) {
      throw failure("Update catalog signature has an invalid size (${signature.size} bytes).")
    }
    verifySignature(payload, signature, publicKeyPem)
    return parsePayload(payload)
  }

  fun parsePayload(payload: ByteArray): OpenChamberUpdateCatalog {
    val json = try {
      JSONObject(String(payload, Charsets.UTF_8))
    } catch (e: JSONException) {
      throw failure("Update catalog payload is not valid JSON: ${e.message}", e)
    }
    val schema = json.optInt("schema", -1)
    if (schema != SCHEMA_VERSION) {
      throw failure("Unsupported update catalog schema: $schema.")
    }
    val versionsArray = json.optJSONArray("versions")
      ?: throw failure("Update catalog is missing the versions list.")
    if (versionsArray.length() == 0) {
      throw failure("Update catalog has no versions.")
    }
    if (versionsArray.length() > MAX_VERSIONS) {
      throw failure("Update catalog has too many versions (${versionsArray.length()}).")
    }
    val entries = ArrayList<OpenChamberCatalogEntry>(versionsArray.length())
    val seen = HashSet<SemanticVersion>()
    for (index in 0 until versionsArray.length()) {
      val entryJson = versionsArray.optJSONObject(index)
        ?: throw failure("Update catalog version entry $index is not an object.")
      val entry = parseEntry(entryJson)
      val semver = entry.semanticVersion
      if (!semver.isStable) {
        throw failure("Update catalog entry '${entry.version}' is not a stable version.")
      }
      if (!seen.add(semver)) {
        throw failure("Update catalog contains duplicate version '${entry.version}'.")
      }
      entries.add(entry)
    }
    return OpenChamberUpdateCatalog(schema = schema, versions = entries)
  }

  private fun parseEntry(json: JSONObject): OpenChamberCatalogEntry {
    val versionText = json.optString("version").trim()
    val version = SemanticVersion.parse(versionText)
      ?: throw failure("Update catalog has an invalid version: '$versionText'.")
    val canonicalVersion = version.toString()
    if (versionText != canonicalVersion) {
      throw failure("Update catalog version '$versionText' must use canonical form '$canonicalVersion'.")
    }
    val minNode = readRequiredVersion(json, "minNodeVersion")
    val packageJson = readPackageJson(json, versionText)
    val artifactJson = json.optJSONObject("artifact")
      ?: throw failure("Update catalog entry $versionText is missing artifact metadata.")
    val rawUrl = artifactJson.optString("url").trim()
    val url = try {
      HttpDownloader.parseDownloadUrl(rawUrl).toString()
    } catch (e: RuntimeFailure) {
      throw failure("Update artifact URL for $versionText is invalid: ${e.message}", e)
    }
    val sha = HttpDownloader.sha256OrNull(artifactJson.optString("sha256"))
      ?: throw failure("Update artifact for $versionText has an invalid SHA-256 checksum.")
    val sizeBytes = artifactJson.optLong("sizeBytes", -1L)
    if (sizeBytes <= 0L || sizeBytes > MAX_ARTIFACT_BYTES) {
      throw failure("Update artifact for $versionText has an invalid size: $sizeBytes bytes.")
    }
    val changelog = readChangelog(json, versionText)
    val releaseUrl = readReleaseUrl(json, versionText)
    return OpenChamberCatalogEntry(
      version = versionText,
      minNodeVersion = minNode,
      packageJson = packageJson,
      artifact = OpenChamberUpdateArtifact(url = url, sha256 = sha, sizeBytes = sizeBytes),
      changelog = changelog,
      releaseUrl = releaseUrl,
    )
  }

  private fun readRequiredVersion(json: JSONObject, key: String): String {
    if (!json.has(key) || json.isNull(key)) {
      throw failure("Update catalog entry is missing $key.")
    }
    val value = json.optString(key).trim()
    val parsed = SemanticVersion.parse(value)
      ?: throw failure("Update catalog entry has an invalid $key: '$value'.")
    if (value != parsed.toString()) {
      throw failure("Update catalog $key '$value' must use canonical form '${parsed}'.")
    }
    return value
  }

  private fun readPackageJson(json: JSONObject, expectedVersion: String): String {
    if (!json.has("packageJson") || json.isNull("packageJson")) {
      throw failure("Update catalog entry $expectedVersion is missing packageJson.")
    }
    val packageJson = json.optString("packageJson")
    if (packageJson.isBlank() || packageJson.length > MAX_PACKAGE_JSON_CHARS) {
      throw failure("Update catalog packageJson for $expectedVersion has an invalid size.")
    }
    val root = try {
      JSONObject(packageJson)
    } catch (e: JSONException) {
      throw failure("Update catalog packageJson for $expectedVersion is not valid JSON: ${e.message}", e)
    }
    val dependencies = root.optJSONObject("dependencies")
      ?: throw failure("Update catalog packageJson for $expectedVersion is missing dependencies.")
    val versionSpec = dependencies.optString(PACKAGE_NAME)
    if (versionSpec != expectedVersion) {
      throw failure(
        "Update catalog packageJson pins $PACKAGE_NAME to '$versionSpec' instead of '$expectedVersion'.",
      )
    }
    return packageJson
  }

  private fun readChangelog(json: JSONObject, version: String): String {
    if (!json.has("changelog") || json.isNull("changelog")) {
      throw failure("Update catalog entry $version is missing changelog.")
    }
    val changelog = json.optString("changelog").trim()
    if (changelog.isEmpty()) {
      throw failure("Update catalog changelog for $version is empty.")
    }
    if (changelog.length > MAX_CHANGELOG_CHARS) {
      throw failure(
        "Update catalog changelog for $version exceeds $MAX_CHANGELOG_CHARS characters.",
      )
    }
    if (changelog.indexOf('\u0000') >= 0) {
      throw failure("Update catalog changelog for $version contains a NUL character.")
    }
    return changelog
  }

  private fun readReleaseUrl(json: JSONObject, version: String): String {
    if (!json.has("releaseUrl") || json.isNull("releaseUrl")) {
      throw failure("Update catalog entry $version is missing releaseUrl.")
    }
    val raw = json.optString("releaseUrl").trim()
    if (raw.isEmpty() || raw.length > MAX_RELEASE_URL_CHARS) {
      throw failure("Update catalog releaseUrl for $version has an invalid size.")
    }
    return try {
      HttpDownloader.parseDownloadUrl(raw).toString()
    } catch (e: RuntimeFailure) {
      throw failure("Update catalog releaseUrl for $version must be HTTPS: ${e.message}", e)
    }
  }

  private fun decodeBase64(value: String, label: String): ByteArray =
    try {
      Base64.getDecoder().decode(value)
    } catch (e: IllegalArgumentException) {
      throw failure("Update catalog $label is not valid base64.", e)
    }

  internal fun verifySignature(payload: ByteArray, signature: ByteArray, publicKeyPem: String) {
    val publicKey = decodePublicKey(publicKeyPem)
    val verified = try {
      val verifier = Signature.getInstance("SHA256withECDSA")
      verifier.initVerify(publicKey)
      verifier.update(payload)
      verifier.verify(signature)
    } catch (e: GeneralSecurityException) {
      throw failure("Unable to verify update catalog signature: ${e.message}", e)
    }
    if (!verified) {
      throw failure("Update catalog signature is invalid.")
    }
  }

  internal fun decodePublicKey(publicKeyPem: String): PublicKey {
    val base64 = publicKeyPem.lineSequence()
      .map { it.trim() }
      .filter { it.isNotEmpty() && !it.startsWith("-----") }
      .joinToString("")
    if (base64.isEmpty()) {
      throw failure("Update signing public key is empty.")
    }
    val encoded = try {
      Base64.getDecoder().decode(base64)
    } catch (e: IllegalArgumentException) {
      throw failure("Update signing public key is not valid base64.", e)
    }
    val key = try {
      KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(encoded))
    } catch (e: GeneralSecurityException) {
      throw failure("Update signing public key is not a valid EC key: ${e.message}", e)
    }
    val ec = key as? ECPublicKey
      ?: throw failure("Update signing public key must be an EC P-256 key.")
    if (ec.params.curve.field.fieldSize != 256) {
      throw failure("Update signing public key must use the P-256 curve.")
    }
    return key
  }

  private fun failure(message: String, cause: Throwable? = null): RuntimeFailure =
    RuntimeFailure(
      "verify",
      message,
      "Check that the OpenChamber version catalog was published by the Pocket Chamber release key.",
      cause,
    )
}
