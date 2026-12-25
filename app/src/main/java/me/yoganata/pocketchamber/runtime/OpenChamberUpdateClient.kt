package me.yoganata.pocketchamber.runtime

import java.io.File
import java.io.IOException
import org.json.JSONException
import org.json.JSONObject

internal fun readInstalledOpenChamberVersion(layout: RuntimeLayout): String? =
  OpenChamberTree.capabilities(layout.appDir)?.version

sealed interface OpenChamberUpdateCheckResult {
  val installedVersion: String

  data class UpToDate(
    override val installedVersion: String,
    val latestVersion: String,
  ) : OpenChamberUpdateCheckResult

  data class Available(
    override val installedVersion: String,
    val entry: OpenChamberCatalogEntry,
    val incompatibleReason: String?,
  ) : OpenChamberUpdateCheckResult
}

data class OpenChamberCatalogStatus(
  val installedVersion: String?,
  val nodeVersion: SemanticVersion?,
  val entries: List<OpenChamberCatalogEntry>,
  val compatibility: Map<String, String?>,
) {
  fun compatibilityProblem(entry: OpenChamberCatalogEntry): String? =
    compatibility[entry.version]
}

/**
 * Fetches and verifies the signed stable version catalog, selects catalog versions compatible
 * with the installed Node.js runtime, and caches per-version changelogs for offline reading.
 */
class OpenChamberUpdateClient(
  val layout: RuntimeLayout,
  private val downloader: HttpDownloader = HttpDownloader(),
  private val manifestUrl: String = MANIFEST_URL,
  private val publicKeyPem: String = "",
  private val nodeVersion: () -> SemanticVersion? = { RuntimeVersionProbe(layout).nodeVersion() },
  private val manifestFetcher: suspend (url: String, maxBytes: Int) -> String = { url, maxBytes ->
    downloader.fetchText(
      url = url,
      maxBytes = maxBytes,
      connectTimeoutMs = CATALOG_CONNECT_TIMEOUT_MS,
      readTimeoutMs = CATALOG_READ_TIMEOUT_MS,
    )
  },
) {
  fun installedVersion(): String? = readInstalledOpenChamberVersion(layout)

  suspend fun fetchCatalog(): OpenChamberUpdateCatalog {
    if (manifestUrl.isBlank()) {
      throw RuntimeFailure(
        "update",
        "The OpenChamber update catalog URL is not configured.",
        "Configure the release catalog URL before checking for updates.",
      )
    }
    if (publicKeyPem.isBlank()) {
      throw RuntimeFailure(
        "update",
        "The OpenChamber update signing key is not configured.",
        "Build Pocket Chamber with the release public key before checking for updates.",
      )
    }
    val envelope = manifestFetcher(
      manifestUrl,
      OpenChamberUpdateManifestParser.MAX_ENVELOPE_BYTES,
    )
    val catalog = OpenChamberUpdateManifestParser.parseVerifiedEnvelope(envelope, publicKeyPem)
    OpenChamberCatalogCache.store(layout, catalog)
    return catalog
  }

  /** Verifies the signed catalog and returns every stable entry with Node compatibility notes. */
  suspend fun status(): OpenChamberCatalogStatus {
    val catalog = fetchCatalog()
    val node = nodeVersion()
    val entries = catalog.versionsNewestFirst()
    val compatibility = entries.associate { entry -> entry.version to compatibilityProblem(entry, node) }
    return OpenChamberCatalogStatus(
      installedVersion = installedVersion(),
      nodeVersion = node,
      entries = entries,
      compatibility = compatibility,
    )
  }

  suspend fun check(): OpenChamberUpdateCheckResult {
    val installed = installedVersion()
      ?: throw RuntimeFailure(
        "update",
        "OpenChamber is not installed yet.",
        "Finish runtime setup before checking for OpenChamber updates.",
      )
    val installedSemver = SemanticVersion.parse(installed)
      ?: throw RuntimeFailure(
        "update",
        "Unable to read the installed OpenChamber version '$installed'.",
        "Reinstall the runtime or verify the OpenChamber package tree.",
      )
    val catalog = fetchCatalog()
    val latest = catalog.latest()
      ?: throw RuntimeFailure("verify", "The update catalog has no stable versions.")
    if (latest.semanticVersion <= installedSemver) {
      return OpenChamberUpdateCheckResult.UpToDate(installed, latest.version)
    }
    return OpenChamberUpdateCheckResult.Available(
      installedVersion = installed,
      entry = latest,
      incompatibleReason = compatibilityProblem(latest),
    )
  }

  /** Picks the newest stable catalog version compatible with this device's Node.js runtime. */
  suspend fun freshInstallEntry(): OpenChamberCatalogEntry? {
    val catalog = fetchCatalog()
    val node = nodeVersion()
    return catalog.versionsNewestFirst().firstOrNull { entry -> compatibilityProblem(entry, node) == null }
  }

  fun compatibilityProblem(entry: OpenChamberCatalogEntry): String? =
    compatibilityProblem(entry, nodeVersion())

  private fun compatibilityProblem(
    entry: OpenChamberCatalogEntry,
    node: SemanticVersion?,
  ): String? {
    val minNode = SemanticVersion.parse(entry.minNodeVersion)
      ?: return "The catalog entry for ${entry.version} does not declare a valid Node.js requirement."
    if (node == null) {
      return "The installed Node.js version could not be determined."
    }
    if (node < minNode) {
      return "OpenChamber ${entry.version} needs Node.js $minNode or newer; this runtime has $node."
    }
    return null
  }

  fun requireCompatible(entry: OpenChamberCatalogEntry) {
    val problem = compatibilityProblem(entry) ?: return
    throw RuntimeFailure(
      "update",
      problem,
      "Install a newer runtime bundle or APK that provides the required Node.js version.",
    )
  }

  fun cachedChangelog(version: String): CachedOpenChamberChangelog? =
    OpenChamberCatalogCache.read(layout, version)

  companion object {
    const val MANIFEST_URL =
      "https://github.com/Yoganataa/pocket-chamber/releases/latest/download/openchamber-update.json"
    const val PUBLIC_KEY_ASSET = SignedUpdateEnvelope.PUBLIC_KEY_ASSET
    private const val CATALOG_CONNECT_TIMEOUT_MS = 10_000
    private const val CATALOG_READ_TIMEOUT_MS = 15_000
  }
}
