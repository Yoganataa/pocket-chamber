package me.yoganata.pocketchamber.ui.components

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember

/**
 * Bridges `WebChromeClient.onShowFileChooser` onto the system document picker and keeps a single
 * in-flight callback so a repeated request cancels the previous one instead of leaking it.
 */
@Composable
fun rememberLocalFileChooser(): (ValueCallback<Array<Uri>>?, WebChromeClient.FileChooserParams?) -> Boolean {
  val pending = remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
  val launcher = rememberLauncherForActivityResult(
    ActivityResultContracts.StartActivityForResult(),
  ) { result ->
    val callback = pending.value
    pending.value = null
    if (callback == null) return@rememberLauncherForActivityResult
    val data = result.data
    val uris: Array<Uri>? = when {
      result.resultCode != Activity.RESULT_OK || data == null -> null
      data.clipData != null -> {
        val clip = data.clipData
        if (clip == null) null else Array(clip.itemCount) { index -> clip.getItemAt(index).uri }
      }
      data.data != null -> arrayOf(data.data!!)
      else -> null
    }
    callback.onReceiveValue(uris)
  }

  DisposableEffect(Unit) {
    onDispose {
      pending.value?.onReceiveValue(null)
      pending.value = null
    }
  }

  return remember(launcher) {
    { filePathCallback, fileChooserParams ->
      if (filePathCallback == null) {
        false
      } else {
        pending.value?.onReceiveValue(null)
        pending.value = filePathCallback
        try {
          val intent = fileChooserParams?.createIntent()
            ?: Intent(Intent.ACTION_GET_CONTENT).apply {
              addCategory(Intent.CATEGORY_OPENABLE)
              type = "*/*"
            }
          launcher.launch(intent)
          true
        } catch (error: ActivityNotFoundException) {
          pending.value = null
          filePathCallback.onReceiveValue(null)
          false
        }
      }
    }
  }
}
