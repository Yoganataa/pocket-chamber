package me.yoganata.pocketchamber.runtime

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.StatFs
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class HostApkMetadata(
  val packageName: String?,
  val versionCode: Long,
  val versionName: String?,
  val signerDigests: Set<String>,
)

fun interface HostApkMetadataReader {
  fun read(apkFile: File): HostApkMetadata?
}

class AndroidHostApkMetadataReader(context: Context) : HostApkMetadataReader {
  private val appContext = context.applicationContext

  override fun read(apkFile: File): HostApkMetadata? {
    val info = appContext.packageManager.getPackageArchiveInfo(
      apkFile.absolutePath,
      PackageManager.GET_SIGNING_CERTIFICATES,
    ) ?: return null
    val signers = info.signingInfo?.apkContentsSigners.orEmpty()
    return HostApkMetadata(
      packageName = info.packageName,
      versionCode = info.longVersionCode,
      versionName = info.versionName,
      signerDigests = signers.map { signature -> sha256Hex(signature.toByteArray()) }.toSet(),
    )
  }
}

object HostUpdateApkVerifier {
  fun verify(
    metadata: HostApkMetadata?,
    manifest: HostUpdateManifest,
    installedPackageName: String,
    installedVersionCode: Long,
    installedSignerDigests: Set<String>,
  ) {
    val apk = metadata ?: throw failure("The downloaded update is not a valid APK.")
    if (apk.packageName != installedPackageName) {
      throw failure(
        "The downloaded update is for ${apk.packageName ?: "an unknown package"} instead of $installedPackageName.",
      )
    }
    if (apk.versionCode != manifest.versionCode) {
      throw failure(
        "The downloaded update has build ${apk.versionCode} instead of ${manifest.versionCode}.",
      )
    }
    if (apk.versionName != manifest.versionName) {
      throw failure(
        "The downloaded update reports version ${apk.versionName ?: "unknown"} instead of ${manifest.versionName}.",
      )
    }
    if (apk.versionCode <= installedVersionCode) {
      throw failure(
        "The downloaded update build ${apk.versionCode} is not newer than installed build $installedVersionCode.",
      )
    }
    if (
      installedSignerDigests.isEmpty() ||
      apk.signerDigests.isEmpty() ||
      apk.signerDigests != installedSignerDigests
    ) {
      throw failure("The downloaded update is not signed by the same key as the installed app.")
    }
  }

  private fun failure(message: String): RuntimeFailure =
    RuntimeFailure(
      "verify",
      message,
      "Download the app update again from the signed release manifest.",
    )
}

/**
 * Downloads, verifies, and hands a signed host APK to Android's package installer. Installation
 * always requires the user to confirm in the system installer, after allowing installs from this
 * source when Android asks.
 */
class HostUpdateInstaller(
  context: Context,
  availableBytes: () -> Long = { StatFs(context.filesDir.absolutePath).availableBytes },
  private val apkMetadataReader: HostApkMetadataReader = AndroidHostApkMetadataReader(context),
  private val installedVersionCode: () -> Long = { installedHostVersion(context).versionCode },
  private val installedSignerDigests: () -> Set<String> = { currentHostSignerDigests(context) },
  private val updatesDir: File = File(context.cacheDir, UPDATE_DIR),
  private val download: suspend (
    url: String,
    destination: File,
    sha256: String,
    sizeBytes: Long,
    onBytes: (Long, Long) -> Unit,
  ) -> Unit = { url, destination, sha256, sizeBytes, onBytes ->
    HttpDownloader().ensureDownloaded(url, destination, sha256, sizeBytes, onBytes)
  },
) {
  private val appContext = context.applicationContext
  private val availableBytes = availableBytes

  suspend fun downloadAndVerify(
    manifest: HostUpdateManifest,
    onProgress: (done: Long, total: Long) -> Unit,
  ): File = withContext(Dispatchers.IO) {
    StorageGuard.requireSpace(
      availableBytes(),
      StorageGuard.requiredBytes(
        downloadBytes = manifest.artifact.sizeBytes,
        installedBytes = 0L,
        openChamberBytes = 0L,
      ),
    )
    if (!updatesDir.isDirectory && !updatesDir.mkdirs() && !updatesDir.isDirectory) {
      throw RuntimeFailure(
        "storage",
        "Unable to create the app update cache directory.",
        "Free up storage and retry.",
      )
    }
    val destination = File(updatesDir, "host-update-${manifest.versionCode}.apk")
    cleanStale(destination)
    download(
      manifest.artifact.url,
      destination,
      manifest.artifact.sha256,
      manifest.artifact.sizeBytes,
    ) { done, total ->
      onProgress(done, total)
    }
    val metadata = try {
      apkMetadataReader.read(destination)
    } catch (e: Exception) {
      destination.delete()
      throw RuntimeFailure(
        "verify",
        "Unable to inspect the downloaded app update: ${e.message ?: e::class.java.simpleName}",
        "Download the app update again from the signed release manifest.",
        e,
      )
    }
    try {
      HostUpdateApkVerifier.verify(
        metadata = metadata,
        manifest = manifest,
        installedPackageName = appContext.packageName,
        installedVersionCode = installedVersionCode(),
        installedSignerDigests = installedSignerDigests(),
      )
    } catch (e: RuntimeFailure) {
      destination.delete()
      throw e
    }
    destination
  }

  fun canRequestPackageInstalls(): Boolean =
    appContext.packageManager.canRequestPackageInstalls()

  fun openInstallPermissionSettings() {
    val packageUri = "package:${appContext.packageName}".toUri()
    val direct = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, packageUri)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
      appContext.startActivity(direct)
    } catch (e: ActivityNotFoundException) {
      try {
        appContext.startActivity(fallback)
      } catch (fallbackError: ActivityNotFoundException) {
        throw RuntimeFailure(
          "install",
          "Unable to open Android's install permission settings.",
          "Open Android Settings for this app and allow installs from this source.",
          fallbackError,
        )
      }
    }
  }

  fun launchInstaller(apkFile: File) {
    if (!canRequestPackageInstalls()) {
      throw RuntimeFailure(
        "install",
        "Android has not allowed installs from this source.",
        "Allow installs from this source in Android settings, then try again.",
      )
    }
    if (!apkFile.isFile) {
      throw RuntimeFailure(
        "install",
        "The downloaded app update is missing.",
        "Check for app updates and download it again.",
      )
    }
    val uri = try {
      FileProvider.getUriForFile(appContext, "${appContext.packageName}.files", apkFile)
    } catch (e: IllegalArgumentException) {
      throw RuntimeFailure(
        "install",
        "Unable to share the downloaded update with Android's installer.",
        "Check for app updates and download it again.",
        e,
      )
    }
    val intent = Intent(Intent.ACTION_VIEW).apply {
      setDataAndType(uri, APK_MIME_TYPE)
      clipData = ClipData.newUri(appContext.contentResolver, "Pocket Chamber update", uri)
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
      appContext.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
      throw RuntimeFailure(
        "install",
        "No Android package installer is available on this device.",
        "Install the update manually from the release page.",
        e,
      )
    }
  }

  private fun cleanStale(destination: File) {
    val keep = setOf(destination.name, destination.name + ".part")
    updatesDir.listFiles()?.forEach { file ->
      if (file.name !in keep) {
        try {
          FileTrees.deleteTree(file)
        } catch (_: IOException) {
          // Stale cache cleanup is best effort.
        }
      }
    }
  }

  companion object {
    private const val UPDATE_DIR = "updates"
    private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
  }
}

private fun currentHostSignerDigests(context: Context): Set<String> {
  val info = try {
    context.packageManager.getPackageInfo(
      context.packageName,
      PackageManager.GET_SIGNING_CERTIFICATES,
    )
  } catch (e: PackageManager.NameNotFoundException) {
    throw RuntimeFailure(
      "install",
      "Unable to read the installed app signing certificate.",
      "Reinstall the app and try again.",
      e,
    )
  }
  return info.signingInfo?.apkContentsSigners.orEmpty()
    .map { signature -> sha256Hex(signature.toByteArray()) }
    .toSet()
}

private fun sha256Hex(bytes: ByteArray): String =
  MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
