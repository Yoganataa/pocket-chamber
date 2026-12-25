package me.yoganata.pocketchamber.runtime

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Shares one short-lived verified host update manifest between the Settings checks and the
 * background check warmed when the server starts. Installed version metadata is read fresh on
 * every evaluation and errors are never cached.
 */
class HostUpdateCenter(
  private val client: HostUpdateClient,
  private val clock: () -> Long = System::currentTimeMillis,
) {
  private data class CachedManifest(
    val manifest: HostUpdateManifest,
    val fetchedAtMs: Long,
  )

  private val mutex = Mutex()
  @Volatile
  private var cached: CachedManifest? = null

  suspend fun check(force: Boolean = false): HostUpdateCheckResult = mutex.withLock {
    val now = clock()
    val current = cached
    val manifest = if (!force && current != null && now - current.fetchedAtMs in 0..CACHE_TTL_MS) {
      current.manifest
    } else {
      val fresh = client.fetchManifest()
      cached = CachedManifest(manifest = fresh, fetchedAtMs = now)
      fresh
    }
    client.evaluate(manifest)
  }

  fun invalidate() {
    cached = null
  }

  companion object {
    private const val CACHE_TTL_MS = 5L * 60L * 1000L
  }
}
