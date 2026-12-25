package me.yoganata.pocketchamber.runtime

import org.json.JSONException
import org.json.JSONObject

data class HostUpdateArtifact(
  val url: String,
  val sha256: String,
  val sizeBytes: Long,
)

data class HostUpdateManifest(
  val versionCode: Long,
  val versionName: String,
  val artifact: HostUpdateArtifact,
  val changelog: String,
  val releaseUrl: String,
)

/**
 * Parser for the signed host APK update manifest: a detached-signature envelope carrying schema 1
 * host version metadata and an HTTPS APK artifact with pinned SHA-256 and size.
 */
object HostUpdateManifestParser {
  const val ENVELOPE_FORMAT = "pocket-chamber-host-update"
  const val SCHEMA_VERSION = 1
  const val MAX_ARTIFACT_BYTES = 512L * 1024L * 1024L
  const val MAX_ARTIFACT_URL_CHARS = 2_048
  const val MAX_RELEASE_URL_CHARS = 2_048
  const val MAX_CHANGELOG_CHARS = 8_000
  const val MAX_VERSION_NAME_CHARS = 64
  const val MAX_VERSION_CODE = Int.MAX_VALUE.toLong()
  private val VERSION_NAME_REGEX = Regex("^[0-9A-Za-z][0-9A-Za-z._+-]{0,63}$")

  fun parseVerifiedEnvelope(envelopeJson: String, publicKeyPem: String): HostUpdateManifest {
    val payload = SignedUpdateEnvelope.verifyPayload(
      envelopeJson = envelopeJson,
      expectedFormat = ENVELOPE_FORMAT,
      publicKeyPem = publicKeyPem,
      label = "Host update manifest",
    )
    return parsePayload(payload)
  }

  fun parsePayload(payload: ByteArray): HostUpdateManifest {
    val json = try {
      JSONObject(String(payload, Charsets.UTF_8))
    } catch (e: JSONException) {
      throw failure("Host update payload is not valid JSON: ${e.message}", e)
    }
    val schema = readWholeNumber(json.opt("schema")) ?: throw failure("Unsupported host update schema.")
    if (schema != SCHEMA_VERSION.toLong()) {
      throw failure("Unsupported host update schema: $schema.")
    }
    val versionCode = readVersionCode(json)
    val versionName = readVersionName(json)
    val artifact = readArtifact(json)
    val changelog = readChangelog(json)
    val releaseUrl = readReleaseUrl(json)
    return HostUpdateManifest(
      versionCode = versionCode,
      versionName = versionName,
      artifact = artifact,
      changelog = changelog,
      releaseUrl = releaseUrl,
    )
  }

  private fun readVersionCode(json: JSONObject): Long {
    val raw = json.opt("versionCode") ?: throw failure("Host update manifest is missing versionCode.")
    val value = readWholeNumber(raw)
      ?: throw failure("Host update versionCode is invalid: $raw")
    if (value < 1L || value > MAX_VERSION_CODE) {
      throw failure("Host update versionCode is out of range: $value")
    }
    return value
  }

  private fun readVersionName(json: JSONObject): String {
    val raw = json.opt("versionName")
    if (raw !is String) {
      throw failure("Host update manifest is missing versionName.")
    }
    if (raw != raw.trim() || !VERSION_NAME_REGEX.matches(raw)) {
      throw failure("Host update versionName is invalid: '$raw'.")
    }
    return raw
  }

  private fun readArtifact(json: JSONObject): HostUpdateArtifact {
    val artifact = json.optJSONObject("artifact")
      ?: throw failure("Host update manifest is missing artifact metadata.")
    val urlRaw = artifact.opt("url")
    if (urlRaw !is String) {
      throw failure("Host update artifact URL is missing.")
    }
    val trimmedUrl = urlRaw.trim()
    if (trimmedUrl.isEmpty() || trimmedUrl.length > MAX_ARTIFACT_URL_CHARS) {
      throw failure("Host update artifact URL has an invalid size.")
    }
    val url = try {
      HttpDownloader.parseDownloadUrl(trimmedUrl).toString()
    } catch (e: RuntimeFailure) {
      throw failure("Host update artifact URL is invalid: ${e.message}", e)
    }
    val shaRaw = artifact.opt("sha256")
    if (shaRaw !is String) {
      throw failure("Host update artifact is missing sha256.")
    }
    val sha = HttpDownloader.sha256OrNull(shaRaw)
      ?: throw failure("Host update artifact has an invalid SHA-256 checksum.")
    val sizeRaw = artifact.opt("sizeBytes") ?: throw failure("Host update artifact is missing sizeBytes.")
    val size = readWholeNumber(sizeRaw)
      ?: throw failure("Host update artifact has an invalid size: $sizeRaw")
    if (size <= 0L || size > MAX_ARTIFACT_BYTES) {
      throw failure("Host update artifact has an invalid size: $size bytes.")
    }
    return HostUpdateArtifact(url = url, sha256 = sha, sizeBytes = size)
  }

  private fun readChangelog(json: JSONObject): String {
    val raw = json.opt("changelog")
    if (raw !is String) {
      throw failure("Host update manifest is missing changelog.")
    }
    val changelog = raw.trim()
    if (changelog.isEmpty()) {
      throw failure("Host update changelog is empty.")
    }
    if (changelog.length > MAX_CHANGELOG_CHARS) {
      throw failure("Host update changelog exceeds $MAX_CHANGELOG_CHARS characters.")
    }
    if (changelog.indexOf('\u0000') >= 0) {
      throw failure("Host update changelog contains a NUL character.")
    }
    return changelog
  }

  private fun readReleaseUrl(json: JSONObject): String {
    val raw = json.opt("releaseUrl")
    if (raw !is String) {
      throw failure("Host update manifest is missing releaseUrl.")
    }
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed.length > MAX_RELEASE_URL_CHARS) {
      throw failure("Host update releaseUrl has an invalid size.")
    }
    return try {
      HttpDownloader.parseDownloadUrl(trimmed).toString()
    } catch (e: RuntimeFailure) {
      throw failure("Host update releaseUrl must be HTTPS: ${e.message}", e)
    }
  }

  private fun readWholeNumber(value: Any?): Long? {
    val number = value as? Number ?: return null
    val double = number.toDouble()
    if (!double.isFinite()) return null
    val long = number.toLong()
    if (double != long.toDouble()) return null
    return long
  }

  private fun failure(message: String, cause: Throwable? = null): RuntimeFailure =
    RuntimeFailure(
      "verify",
      message,
      "Check that the host update manifest was published by the Pocket Chamber release key.",
      cause,
    )
}
