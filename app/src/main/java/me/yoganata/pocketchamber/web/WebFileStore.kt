package me.yoganata.pocketchamber.web

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

class WebFileStore(context: Context) {
  private val appContext = context.applicationContext
  private val shareDirectory = File(appContext.cacheDir, SHARE_DIRECTORY)

  private sealed interface Destination {
    data class MediaStoreDownload(val uri: Uri) : Destination
    data class FileDownload(val finalFile: File, val partFile: File) : Destination
    data class ShareFile(val finalFile: File, val partFile: File) : Destination
  }

  private class Transfer(
    val purpose: String,
    val displayName: String,
    val mime: String,
    val expectedBytes: Long,
    val destination: Destination,
    val output: OutputStream,
    var receivedBytes: Long = 0,
  )

  private data class ShareArtifact(val file: File, val mime: String)

  data class FinishedFile(val purpose: String, val name: String)

  data class PreparedShare(val intent: Intent)

  private val transfers = mutableMapOf<String, Transfer>()
  private val completedShares = mutableMapOf<String, ShareArtifact>()

  fun begin(
    transferId: String,
    purpose: String,
    rawName: String?,
    rawMime: String?,
    expectedBytes: Long,
  ) {
    if (!WebFilePolicy.isValidTransferId(transferId)) {
      throw WebBridgeException("TypeError", "Invalid transfer id.")
    }
    if (expectedBytes < 0) {
      throw WebBridgeException("TypeError", "Invalid file size.")
    }
    if (transfers.containsKey(transferId)) {
      throw WebBridgeException("InvalidStateError", "A transfer with this id is already active.")
    }

    val safeName = WebFilePolicy.sanitizeFileName(rawName)
    val mime = WebFilePolicy.sanitizeMimeType(rawMime)
    val transfer = when (purpose) {
      PURPOSE_DOWNLOAD -> beginDownload(transferId, safeName, mime, expectedBytes)
      PURPOSE_SHARE -> beginShare(transferId, safeName, mime, expectedBytes)
      else -> throw WebBridgeException("TypeError", "Unsupported transfer purpose.")
    }
    transfers[transferId] = transfer
  }

  fun writeChunk(transferId: String, encoded: String) {
    val transfer = transfers[transferId]
      ?: throw WebBridgeException("InvalidStateError", "Unknown transfer.")
    if (encoded.length > MAX_ENCODED_CHUNK_LENGTH) {
      failTransfer(transferId, transfer)
      throw WebBridgeException("RangeError", "File chunk is too large.")
    }
    val bytes = try {
      if (encoded.isEmpty()) {
        ByteArray(0)
      } else {
        Base64.decode(encoded, Base64.DEFAULT)
      }
    } catch (error: IllegalArgumentException) {
      failTransfer(transferId, transfer)
      throw WebBridgeException("DataError", "Invalid file chunk.")
    }
    if (transfer.receivedBytes + bytes.size > transfer.expectedBytes) {
      failTransfer(transferId, transfer)
      throw WebBridgeException("InvalidStateError", "File transfer exceeded its expected size.")
    }
    try {
      transfer.output.write(bytes)
    } catch (error: IOException) {
      failTransfer(transferId, transfer)
      throw WebBridgeException("NotReadableError", "Unable to write file.")
    }
    transfer.receivedBytes += bytes.size
  }

  fun finish(transferId: String): FinishedFile {
    val transfer = transfers.remove(transferId)
      ?: throw WebBridgeException("InvalidStateError", "Unknown transfer.")
    if (transfer.receivedBytes != transfer.expectedBytes) {
      abortTransfer(transfer)
      throw WebBridgeException("InvalidStateError", "File transfer incomplete.")
    }
    try {
      transfer.output.flush()
      transfer.output.close()
    } catch (error: Exception) {
      abortTransfer(transfer)
      throw WebBridgeException("NotReadableError", "Unable to finish file.")
    }

    return when (val destination = transfer.destination) {
      is Destination.MediaStoreDownload -> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
          appContext.contentResolver.delete(destination.uri, null, null)
          throw WebBridgeException("NotReadableError", "Unable to finalize download.")
        }
        finalizeMediaStore(destination, transfer)
      }
      is Destination.FileDownload -> {
        if (!destination.partFile.renameTo(destination.finalFile)) {
          destination.partFile.delete()
          throw WebBridgeException("NotReadableError", "Unable to finalize download.")
        }
        FinishedFile(transfer.purpose, transfer.displayName)
      }
      is Destination.ShareFile -> {
        if (!destination.partFile.renameTo(destination.finalFile)) {
          destination.partFile.delete()
          throw WebBridgeException("NotReadableError", "Unable to finalize shared file.")
        }
        completedShares[transferId] = ShareArtifact(destination.finalFile, transfer.mime)
        FinishedFile(transfer.purpose, transfer.displayName)
      }
    }
  }

  fun abort(transferId: String) {
    val transfer = transfers.remove(transferId)
    if (transfer != null) {
      abortTransfer(transfer)
      return
    }
    completedShares.remove(transferId)?.file?.delete()
  }

  fun closeAll() {
    val active = transfers.values.toList()
    transfers.clear()
    active.forEach { transfer -> abortTransfer(transfer) }
  }

  fun prepareShare(
    transferIds: List<String>,
    title: String,
    text: String,
    url: String,
  ): PreparedShare {
    val normalizedTitle = title.trim()
    val normalizedText = text.trim()
    val normalizedUrl = url.trim()
    if (transferIds.isEmpty() && normalizedText.isEmpty() && normalizedUrl.isEmpty()) {
      throw WebBridgeException("TypeError", "Nothing to share.")
    }

    val artifacts = transferIds.map { id ->
      completedShares[id] ?: throw WebBridgeException("InvalidStateError", "Shared file is no longer available.")
    }
    transferIds.forEach { id -> completedShares.remove(id) }
    cleanupShareCache(artifacts.map { artifact -> artifact.file }.toSet())

    val resolver = appContext.contentResolver
    val authority = appContext.packageName + ".files"
    val uris = artifacts.map { artifact -> FileProvider.getUriForFile(appContext, authority, artifact.file) }
    val mime = when {
      artifacts.isEmpty() -> "text/plain"
      artifacts.all { artifact -> artifact.mime == artifacts.first().mime } -> artifacts.first().mime
      else -> "*/*"
    }
    val bodyText = listOf(normalizedText, normalizedUrl).filter { value -> value.isNotEmpty() }.joinToString("\n")

    val send = Intent(if (uris.size > 1) Intent.ACTION_SEND_MULTIPLE else Intent.ACTION_SEND).apply {
      type = mime
      if (uris.size == 1) {
        putExtra(Intent.EXTRA_STREAM, uris[0])
      } else if (uris.size > 1) {
        putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
      }
      if (uris.isNotEmpty()) {
        val clip = ClipData.newUri(resolver, "shared file", uris[0])
        for (index in 1 until uris.size) {
          clip.addItem(ClipData.Item(uris[index]))
        }
        clipData = clip
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
      if (normalizedTitle.isNotEmpty()) putExtra(Intent.EXTRA_SUBJECT, normalizedTitle)
      if (bodyText.isNotEmpty()) putExtra(Intent.EXTRA_TEXT, bodyText)
    }
    val chooser = Intent.createChooser(send, normalizedTitle.ifEmpty { null }).apply {
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return PreparedShare(chooser)
  }

  fun cleanupShareCache(excludedFiles: Set<File> = emptySet()) {
    if (!shareDirectory.exists()) return
    val cutoff = System.currentTimeMillis() - SHARE_CACHE_MAX_AGE_MS
    shareDirectory.listFiles()?.forEach { file ->
      if (file.isFile && file !in excludedFiles && file.lastModified() < cutoff) {
        file.delete()
      }
    }
  }

  private fun beginDownload(
    transferId: String,
    safeName: String,
    mime: String,
    expectedBytes: Long,
  ): Transfer {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      return beginMediaStoreDownload(safeName, mime, expectedBytes)
    }
    val directory = legacyDownloadDirectory()
    val finalFile = WebFilePolicy.uniqueFile(directory, safeName)
    val partFile = File(directory, ".$transferId.part")
    val output = openFileOutput(partFile)
    return Transfer(
      purpose = PURPOSE_DOWNLOAD,
      displayName = finalFile.name,
      mime = mime,
      expectedBytes = expectedBytes,
      destination = Destination.FileDownload(finalFile, partFile),
      output = output,
    )
  }

  private fun beginShare(
    transferId: String,
    safeName: String,
    mime: String,
    expectedBytes: Long,
  ): Transfer {
    ensureShareDirectory()
    val finalFile = WebFilePolicy.uniqueFile(shareDirectory, safeName)
    val partFile = File(shareDirectory, ".$transferId.part")
    val output = openFileOutput(partFile)
    return Transfer(
      purpose = PURPOSE_SHARE,
      displayName = finalFile.name,
      mime = mime,
      expectedBytes = expectedBytes,
      destination = Destination.ShareFile(finalFile, partFile),
      output = output,
    )
  }

  @RequiresApi(Build.VERSION_CODES.Q)
  private fun beginMediaStoreDownload(
    safeName: String,
    mime: String,
    expectedBytes: Long,
  ): Transfer {
    val resolver = appContext.contentResolver
    val values = ContentValues().apply {
      put(MediaStore.Downloads.DISPLAY_NAME, safeName)
      put(MediaStore.Downloads.MIME_TYPE, mime)
      put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
      put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
      ?: throw WebBridgeException("NotReadableError", "Unable to create download.")
    val output = try {
      resolver.openOutputStream(uri, "w")
    } catch (error: Exception) {
      resolver.delete(uri, null, null)
      throw WebBridgeException("NotReadableError", "Unable to open download.")
    }
    if (output == null) {
      resolver.delete(uri, null, null)
      throw WebBridgeException("NotReadableError", "Unable to open download.")
    }
    return Transfer(
      purpose = PURPOSE_DOWNLOAD,
      displayName = safeName,
      mime = mime,
      expectedBytes = expectedBytes,
      destination = Destination.MediaStoreDownload(uri),
      output = output,
    )
  }

  @RequiresApi(Build.VERSION_CODES.Q)
  private fun finalizeMediaStore(destination: Destination.MediaStoreDownload, transfer: Transfer): FinishedFile {
    val values = ContentValues().apply {
      put(MediaStore.Downloads.IS_PENDING, 0)
    }
    val updated = try {
      appContext.contentResolver.update(destination.uri, values, null, null)
    } catch (error: Exception) {
      -1
    }
    if (updated <= 0) {
      appContext.contentResolver.delete(destination.uri, null, null)
      throw WebBridgeException("NotReadableError", "Unable to publish download.")
    }
    return FinishedFile(transfer.purpose, transfer.displayName)
  }

  private fun legacyDownloadDirectory(): File {
    val directory = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
      ?: File(appContext.filesDir, "downloads")
    if (!directory.exists() && !directory.mkdirs()) {
      throw WebBridgeException("NotReadableError", "Unable to create download folder.")
    }
    return directory
  }

  private fun ensureShareDirectory() {
    if (!shareDirectory.exists() && !shareDirectory.mkdirs()) {
      throw WebBridgeException("NotReadableError", "Unable to create share folder.")
    }
  }

  private fun openFileOutput(file: File): OutputStream {
    return try {
      FileOutputStream(file)
    } catch (error: IOException) {
      throw WebBridgeException("NotReadableError", "Unable to create file.")
    }
  }

  private fun failTransfer(transferId: String, transfer: Transfer) {
    transfers.remove(transferId)
    abortTransfer(transfer)
  }

  private fun abortTransfer(transfer: Transfer) {
    try {
      transfer.output.close()
    } catch (error: Exception) {
      // The destination is deleted below even if the stream is already closed.
    }
    when (val destination = transfer.destination) {
      is Destination.MediaStoreDownload -> appContext.contentResolver.delete(destination.uri, null, null)
      is Destination.FileDownload -> destination.partFile.delete()
      is Destination.ShareFile -> destination.partFile.delete()
    }
  }

  companion object {
    const val PURPOSE_DOWNLOAD = "download"
    const val PURPOSE_SHARE = "share"
    private const val SHARE_DIRECTORY = "shared"
    private const val SHARE_CACHE_MAX_AGE_MS = 24 * 60 * 60 * 1000L
    private const val MAX_ENCODED_CHUNK_LENGTH = 6 * 1024 * 1024
  }
}
