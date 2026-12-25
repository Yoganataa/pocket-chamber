package me.yoganata.pocketchamber.runtime

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Shares one signed-catalog fetch between Settings, the web update adapter and background
 * auto-checks for a short window. Errors are never cached.
 */
class OpenChamberUpdateCenter(
  private val client: OpenChamberUpdateClient,
  private val clock: () -> Long = System::currentTimeMillis,
) {
  private data class CachedStatus(
    val status: OpenChamberCatalogStatus,
    val fetchedAtMs: Long,
  )

  private val mutex = Mutex()
  @Volatile
  private var cached: CachedStatus? = null

  suspend fun status(force: Boolean = false): OpenChamberCatalogStatus = mutex.withLock {
    val now = clock()
    val current = cached
    if (!force && current != null && now - current.fetchedAtMs in 0..CACHE_TTL_MS) {
      // Catalog entries stay cached, but the installed version can change after an update,
      // switch, or rollback while the catalog itself is still fresh.
      val installed = client.installedVersion()
      if (installed == current.status.installedVersion) return current.status
      val refreshed = current.status.copy(installedVersion = installed)
      cached = current.copy(status = refreshed)
      return refreshed
    }
    val fresh = client.status()
    cached = CachedStatus(status = fresh, fetchedAtMs = now)
    return fresh
  }

  suspend fun check(force: Boolean = false): OpenChamberUpdateCheckResult {
    val status = status(force)
    val installed = status.installedVersion
      ?: client.installedVersion()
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
    val latest = status.entries.firstOrNull()
      ?: throw RuntimeFailure("verify", "The update catalog has no stable versions.")
    if (latest.semanticVersion <= installedSemver) {
      return OpenChamberUpdateCheckResult.UpToDate(installed, latest.version)
    }
    return OpenChamberUpdateCheckResult.Available(
      installedVersion = installed,
      entry = latest,
      incompatibleReason = status.compatibilityProblem(latest),
    )
  }

  fun cachedStatus(): OpenChamberCatalogStatus? = cached?.status

  fun invalidate() {
    cached = null
  }

  companion object {
    private const val CACHE_TTL_MS = 5L * 60L * 1000L
  }
}
