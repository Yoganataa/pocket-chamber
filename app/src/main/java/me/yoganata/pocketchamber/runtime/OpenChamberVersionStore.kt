package me.yoganata.pocketchamber.runtime

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

data class InstalledOpenChamberVersion(
  val version: String,
  val lockSha256: String,
  val sizeBytes: Long,
  val changelog: String,
  val releaseUrl: String?,
  val bundled: Boolean,
  val installedAtEpochMs: Long,
)

data class InstalledOpenChamberState(
  val activeVersion: String,
  val previousVersion: String?,
  val versions: List<InstalledOpenChamberVersion>,
) {
  fun active(): InstalledOpenChamberVersion =
    versions.firstOrNull { it.version == activeVersion }
      ?: error("Active version $activeVersion is missing from state")

  fun previous(): InstalledOpenChamberVersion? =
    previousVersion?.let { target -> versions.firstOrNull { it.version == target } }

  fun find(version: String): InstalledOpenChamberVersion? {
    val canonical = SemanticVersion.parse(version)?.toString() ?: return null
    return versions.firstOrNull { it.version == canonical }
  }
}

/** Persistent records for installed OpenChamber version trees and active/previous pointers. */
internal object OpenChamberVersionRecords {
  private const val KEY_SCHEMA = "schema"
  private const val KEY_ACTIVE = "activeVersion"
  private const val KEY_PREVIOUS = "previousVersion"
  private const val KEY_VERSIONS = "versions"
  private const val KEY_VERSION = "version"
  private const val KEY_LOCK_SHA256 = "lockSha256"
  private const val KEY_SIZE_BYTES = "sizeBytes"
  private const val KEY_CHANGELOG = "changelog"
  private const val KEY_RELEASE_URL = "releaseUrl"
  private const val KEY_BUNDLED = "bundled"
  private const val KEY_INSTALLED_AT = "installedAt"
  private const val SCHEMA = 1

  fun encode(state: InstalledOpenChamberState): String =
    JSONObject().apply {
      put(KEY_SCHEMA, SCHEMA)
      put(KEY_ACTIVE, state.activeVersion)
      state.previousVersion?.let { put(KEY_PREVIOUS, it) }
      put(
        KEY_VERSIONS,
        JSONArray().apply {
          state.versions.forEach { record ->
            put(
              JSONObject().apply {
                put(KEY_VERSION, record.version)
                put(KEY_LOCK_SHA256, record.lockSha256)
                put(KEY_SIZE_BYTES, record.sizeBytes)
                put(KEY_CHANGELOG, record.changelog)
                record.releaseUrl?.let { put(KEY_RELEASE_URL, it) }
                put(KEY_BUNDLED, record.bundled)
                put(KEY_INSTALLED_AT, record.installedAtEpochMs)
              },
            )
          }
        },
      )
    }.toString()

  fun decode(text: String): InstalledOpenChamberState? {
    val json = try {
      JSONObject(text)
    } catch (e: JSONException) {
      return null
    }
    if (json.optInt(KEY_SCHEMA, -1) != SCHEMA) return null
    val active = canonicalVersion(json.optString(KEY_ACTIVE)) ?: return null
    val previous = if (json.has(KEY_PREVIOUS) && !json.isNull(KEY_PREVIOUS)) {
      canonicalVersion(json.optString(KEY_PREVIOUS)) ?: return null
    } else {
      null
    }
    val versionsArray = json.optJSONArray(KEY_VERSIONS) ?: return null
    val versions = ArrayList<InstalledOpenChamberVersion>(versionsArray.length())
    val seen = HashSet<String>()
    for (index in 0 until versionsArray.length()) {
      val item = versionsArray.optJSONObject(index) ?: return null
      val version = canonicalVersion(item.optString(KEY_VERSION)) ?: return null
      if (!seen.add(version)) return null
      val lockSha = HttpDownloader.sha256OrNull(item.optString(KEY_LOCK_SHA256)) ?: return null
      val size = item.optLong(KEY_SIZE_BYTES, -1L)
      if (size <= 0L) return null
      val changelog = item.optString(KEY_CHANGELOG).takeIf { it.length <= OpenChamberUpdateManifestParser.MAX_CHANGELOG_CHARS }.orEmpty()
      val releaseUrl = if (item.has(KEY_RELEASE_URL) && !item.isNull(KEY_RELEASE_URL)) {
        val raw = item.optString(KEY_RELEASE_URL).trim()
        if (raw.length > OpenChamberUpdateManifestParser.MAX_RELEASE_URL_CHARS) return null
        try {
          HttpDownloader.parseDownloadUrl(raw).toString()
        } catch (e: RuntimeFailure) {
          return null
        }
      } else {
        null
      }
      val installedAt = item.optLong(KEY_INSTALLED_AT, 0L).coerceAtLeast(0L)
      versions.add(
        InstalledOpenChamberVersion(
          version = version,
          lockSha256 = lockSha,
          sizeBytes = size,
          changelog = changelog,
          releaseUrl = releaseUrl,
          bundled = item.optBoolean(KEY_BUNDLED, false),
          installedAtEpochMs = installedAt,
        ),
      )
    }
    if (versions.none { it.version == active }) return null
    if (previous != null && (previous == active || versions.none { it.version == previous })) return null
    return InstalledOpenChamberState(activeVersion = active, previousVersion = previous, versions = versions)
  }

  private fun canonicalVersion(raw: String): String? =
    SemanticVersion.parse(raw.trim())?.toString()
}

/**
 * Stores one active OpenChamber tree at [RuntimeLayout.appDir] and installed inactive versions in
 * per-version slots under `openchamber-versions/`. The active pointer, previous pointer, artifact
 * hashes, sizes and offline changelog metadata live in a single JSON record.
 */
class OpenChamberVersionStore(private val layout: RuntimeLayout) {
  @Synchronized
  fun load(): InstalledOpenChamberState? {
    if (!layout.versionStoreMarker.isFile) return null
    return try {
      OpenChamberVersionRecords.decode(layout.versionStoreMarker.readText())
    } catch (e: IOException) {
      null
    }
  }

  /**
   * Loads the version state, migrating the previously installed active tree (for example the
   * bundled 2.12.0 tree from an earlier APK) into the version store on first use.
   */
  @Synchronized
  fun loadOrBootstrap(): InstalledOpenChamberState? {
    load()?.let { return it }
    // A legacy single-version update may still be waiting for rollback recovery. Defer
    // bootstrapping until recovery restores the real active tree and markers.
    if (layout.updatePendingMarker.isFile) return null
    val capabilities = OpenChamberTree.capabilities(layout.appDir) ?: return null
    val size = FileTrees.sizeBytes(layout.appDir)
    if (size <= 0L) return null
    val version = capabilities.version
    val lockSha = legacyLockSha(version) ?: markerLockSha() ?: treeLockSha() ?: return null
    val record = InstalledOpenChamberVersion(
      version = version,
      lockSha256 = lockSha,
      sizeBytes = size,
      changelog = "",
      releaseUrl = null,
      bundled = true,
      installedAtEpochMs = System.currentTimeMillis(),
    )
    val state = InstalledOpenChamberState(
      activeVersion = version,
      previousVersion = null,
      versions = listOf(record),
    )
    save(state)
    try {
      layout.updateMarker.delete()
    } catch (_: SecurityException) {
      // A leftover legacy marker does not affect the version store.
    }
    return state
  }

  private fun legacyLockSha(version: String): String? {
    val marker = layout.updateMarker
    if (!marker.isFile) return null
    return try {
      val json = JSONObject(marker.readText())
      val recordedVersion = SemanticVersion.parse(json.optString("version"))?.toString()
      if (recordedVersion != version) return null
      if (json.optString("kind") != "packages") return null
      HttpDownloader.sha256OrNull(json.optString("lockSha256"))
    } catch (_: IOException) {
      null
    } catch (_: JSONException) {
      null
    }
  }

  private fun markerLockSha(): String? {
    val marker = layout.openChamberMarker
    if (!marker.isFile) return null
    return try {
      HttpDownloader.sha256OrNull(marker.readText().trim())
    } catch (_: IOException) {
      null
    }
  }

  private fun treeLockSha(): String? {
    val lockfile = File(layout.appDir, "package-lock.json")
    if (!lockfile.isFile || lockfile.length() <= 0L) return null
    return try {
      val digest = java.security.MessageDigest.getInstance("SHA-256")
      lockfile.inputStream().use { input ->
        val buffer = ByteArray(32 * 1024)
        while (true) {
          val read = input.read(buffer)
          if (read < 0) break
          if (read > 0) digest.update(buffer, 0, read)
        }
      }
      digest.digest().joinToString("") { "%02x".format(it) }
    } catch (_: IOException) {
      null
    } catch (_: java.security.NoSuchAlgorithmException) {
      null
    }
  }

  @Synchronized
  fun save(state: InstalledOpenChamberState) {
    val encoded = OpenChamberVersionRecords.encode(state)
    val marker = layout.versionStoreMarker
    marker.parentFile?.let(layout::ensureDir)
    val temp = File(marker.parentFile, marker.name + ".tmp")
    try {
      temp.writeText(encoded)
      FileTrees.moveAtomically(temp, marker)
    } catch (e: IOException) {
      temp.delete()
      throw RuntimeFailure(
        "state",
        "Unable to write OpenChamber version state: ${e.message}",
        "Free storage and retry.",
        e,
      )
    }
  }

  @Synchronized
  fun clear() {
    Files.deleteIfExists(layout.versionStoreMarker.toPath())
    try {
      FileTrees.deleteTree(layout.openChamberVersionsDir)
    } catch (e: IOException) {
      throw RuntimeFailure(
        "storage",
        "Unable to clear installed OpenChamber versions: ${e.message}",
        "Free storage and retry.",
        e,
      )
    }
  }

  fun slotDir(version: String): File {
    val canonical = SemanticVersion.parse(version)?.toString()
      ?: throw RuntimeFailure("state", "Invalid OpenChamber version '$version'.")
    return File(layout.openChamberVersionsDir, canonical)
  }

  fun record(
    version: String,
    lockSha256: String,
    sizeBytes: Long,
    changelog: String,
    releaseUrl: String?,
    bundled: Boolean,
  ): InstalledOpenChamberVersion {
    val canonical = SemanticVersion.parse(version)?.toString()
      ?: throw RuntimeFailure("verify", "Invalid OpenChamber version '$version'.")
    val sha = HttpDownloader.sha256OrNull(lockSha256)
      ?: throw RuntimeFailure("verify", "Invalid OpenChamber lockfile SHA-256.")
    if (sizeBytes <= 0L) {
      throw RuntimeFailure("verify", "Invalid OpenChamber tree size for $canonical.")
    }
    return InstalledOpenChamberVersion(
      version = canonical,
      lockSha256 = sha,
      sizeBytes = sizeBytes,
      changelog = changelog.take(OpenChamberUpdateManifestParser.MAX_CHANGELOG_CHARS),
      releaseUrl = releaseUrl,
      bundled = bundled,
      installedAtEpochMs = System.currentTimeMillis(),
    )
  }

  fun installedSlotVersions(): List<String> {
    val dirs = layout.openChamberVersionsDir.listFiles() ?: return emptyList()
    return dirs.filter { it.isDirectory }.mapNotNull { SemanticVersion.parse(it.name)?.toString() }.sorted()
  }
}
