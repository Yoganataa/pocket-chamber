package me.yoganata.pocketchamber.runtime

import java.io.File
import java.io.IOException
import org.json.JSONException
import org.json.JSONObject

data class CachedOpenChamberChangelog(
  val version: String,
  val changelog: String,
  val releaseUrl: String?,
)

/**
 * Local per-version changelog cache populated from the signed catalog. Cache writes are best
 * effort: changelog caching must never block an install, switch, or rollback.
 */
object OpenChamberCatalogCache {
  private const val KEY_VERSION = "version"
  private const val KEY_CHANGELOG = "changelog"
  private const val KEY_RELEASE_URL = "releaseUrl"
  private const val MAX_CACHE_FILE_BYTES =
    OpenChamberUpdateManifestParser.MAX_CHANGELOG_CHARS * 4 +
      OpenChamberUpdateManifestParser.MAX_RELEASE_URL_CHARS +
      512

  fun store(layout: RuntimeLayout, catalog: OpenChamberUpdateCatalog) {
    for (entry in catalog.versions) {
      store(layout, entry.version, entry.changelog, entry.releaseUrl)
    }
  }

  fun store(
    layout: RuntimeLayout,
    version: String,
    changelog: String,
    releaseUrl: String?,
  ) {
    val canonical = SemanticVersion.parse(version)?.toString() ?: return
    if (changelog.isBlank() || changelog.length > OpenChamberUpdateManifestParser.MAX_CHANGELOG_CHARS) return
    try {
      val dir = layout.catalogCacheDir
      layout.ensureDir(dir)
      val target = File(dir, "$canonical.json")
      val temp = File(dir, "$canonical.json.tmp")
      val body = JSONObject().apply {
        put(KEY_VERSION, canonical)
        put(KEY_CHANGELOG, changelog)
        releaseUrl?.let { put(KEY_RELEASE_URL, it) }
      }.toString()
      if (body.toByteArray(Charsets.UTF_8).size > MAX_CACHE_FILE_BYTES) return
      temp.writeText(body)
      FileTrees.moveAtomically(temp, target)
    } catch (_: IOException) {
      // Caching is optional; offline metadata still carries changelog for installed versions.
    } catch (_: RuntimeFailure) {
      // Ignore cache directory failures.
    }
  }

  fun read(layout: RuntimeLayout, version: String): CachedOpenChamberChangelog? {
    val canonical = SemanticVersion.parse(version)?.toString() ?: return null
    val file = File(layout.catalogCacheDir, "$canonical.json")
    if (!file.isFile || file.length() > MAX_CACHE_FILE_BYTES) return null
    val text = try {
      file.readText()
    } catch (_: IOException) {
      return null
    }
    val json = try {
      JSONObject(text)
    } catch (_: JSONException) {
      return null
    }
    if (json.optString(KEY_VERSION) != canonical) return null
    val changelog = json.optString(KEY_CHANGELOG).trim()
    if (changelog.isEmpty() || changelog.length > OpenChamberUpdateManifestParser.MAX_CHANGELOG_CHARS) {
      return null
    }
    val releaseUrl = if (json.has(KEY_RELEASE_URL) && !json.isNull(KEY_RELEASE_URL)) {
      val raw = json.optString(KEY_RELEASE_URL).trim()
      try {
        HttpDownloader.parseDownloadUrl(raw).toString()
      } catch (_: RuntimeFailure) {
        null
      }
    } else {
      null
    }
    return CachedOpenChamberChangelog(canonical, changelog, releaseUrl)
  }

  fun clear(layout: RuntimeLayout) {
    try {
      FileTrees.clearDirectoryContents(layout.catalogCacheDir)
    } catch (_: IOException) {
      // Ignore cleanup failures.
    }
  }
}
