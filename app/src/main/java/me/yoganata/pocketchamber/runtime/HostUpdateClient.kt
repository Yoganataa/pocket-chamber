package me.yoganata.pocketchamber.runtime

import android.content.Context
import android.content.pm.PackageManager

data class InstalledHostVersion(
  val versionCode: Long,
  val versionName: String,
)

sealed interface HostUpdateCheckResult {
  val installedVersionCode: Long
  val installedVersionName: String

  data class UpToDate(
    override val installedVersionCode: Long,
    override val installedVersionName: String,
    val latestVersionCode: Long,
    val latestVersionName: String,
  ) : HostUpdateCheckResult

  data class Available(
    override val installedVersionCode: Long,
    override val installedVersionName: String,
    val manifest: HostUpdateManifest,
  ) : HostUpdateCheckResult
}

fun installedHostVersion(context: Context): InstalledHostVersion {
  val packageManager = context.packageManager
  val info = try {
    packageManager.getPackageInfo(context.packageName, 0)
  } catch (e: PackageManager.NameNotFoundException) {
    throw RuntimeFailure(
      "version",
      "Unable to read the installed Pocket Chamber version.",
      "Reinstall the app and try again.",
      e,
    )
  }
  return InstalledHostVersion(
    versionCode = info.longVersionCode,
    versionName = info.versionName?.trim()?.takeIf { it.isNotEmpty() } ?: "unknown",
  )
}

/**
 * Fetches and verifies the signed host update manifest, then compares its version code with the
 * installed APK. Android's package installer remains the only way the APK is installed.
 */
class HostUpdateClient(
  private val manifestUrl: String = MANIFEST_URL,
  private val publicKeyPem: String = "",
  private val downloader: HttpDownloader = HttpDownloader(),
  private val installedVersion: () -> InstalledHostVersion,
  private val manifestFetcher: suspend (url: String, maxBytes: Int) -> String = { url, maxBytes ->
    downloader.fetchText(
      url = url,
      maxBytes = maxBytes,
      connectTimeoutMs = MANIFEST_CONNECT_TIMEOUT_MS,
      readTimeoutMs = MANIFEST_READ_TIMEOUT_MS,
    )
  },
) {
  fun installedVersion(): InstalledHostVersion = installedVersion.invoke()

  suspend fun fetchManifest(): HostUpdateManifest {
    if (manifestUrl.isBlank()) {
      throw RuntimeFailure(
        "update",
        "The app update manifest URL is not configured.",
        "Configure the release manifest URL before checking for app updates.",
      )
    }
    if (publicKeyPem.isBlank()) {
      throw RuntimeFailure(
        "update",
        "The app update signing key is not configured.",
        "Build Pocket Chamber with the release public key before checking for app updates.",
      )
    }
    val envelope = manifestFetcher(manifestUrl, SignedUpdateEnvelope.MAX_ENVELOPE_BYTES)
    return HostUpdateManifestParser.parseVerifiedEnvelope(envelope, publicKeyPem)
  }

  fun evaluate(manifest: HostUpdateManifest): HostUpdateCheckResult {
    val installed = installedVersion()
    return if (manifest.versionCode > installed.versionCode) {
      HostUpdateCheckResult.Available(
        installedVersionCode = installed.versionCode,
        installedVersionName = installed.versionName,
        manifest = manifest,
      )
    } else {
      HostUpdateCheckResult.UpToDate(
        installedVersionCode = installed.versionCode,
        installedVersionName = installed.versionName,
        latestVersionCode = manifest.versionCode,
        latestVersionName = manifest.versionName,
      )
    }
  }

  suspend fun check(): HostUpdateCheckResult = evaluate(fetchManifest())

  companion object {
    const val MANIFEST_URL =
      "https://github.com/Yoganataa/pocket-chamber/releases/latest/download/host-update.json"
    const val PUBLIC_KEY_ASSET = SignedUpdateEnvelope.PUBLIC_KEY_ASSET
    private const val MANIFEST_CONNECT_TIMEOUT_MS = 10_000
    private const val MANIFEST_READ_TIMEOUT_MS = 15_000
  }
}
