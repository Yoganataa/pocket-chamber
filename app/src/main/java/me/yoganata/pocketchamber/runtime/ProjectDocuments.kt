package me.yoganata.pocketchamber.runtime

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileOutputStream

/** Bridges Storage Access Framework URIs to [ProjectStore] without requesting broad storage permissions. */
class ProjectDocuments(
  private val context: Context,
  private val store: ProjectStore,
) {
  fun importZip(uri: Uri): ProjectSummary {
    val name = DocumentFile.fromSingleUri(context, uri)?.name?.takeIf { it.isNotBlank() } ?: "imported-project.zip"
    val input = context.contentResolver.openInputStream(uri)
      ?: throw RuntimeFailure(
        "projects",
        "Unable to open the selected archive.",
        "Pick the .zip file again from the system picker.",
      )
    return input.use { store.importZip(it, name) }
  }

  fun importFolder(treeUri: Uri): ProjectSummary {
    val root = DocumentFile.fromTreeUri(context, treeUri)
      ?: throw RuntimeFailure(
        "projects",
        "Unable to open the selected folder.",
        "Pick the folder again from the system picker.",
      )
    if (!root.isDirectory) {
      throw RuntimeFailure(
        "projects",
        "The selected item is not a folder.",
        "Choose a folder to import.",
      )
    }
    val name = root.name?.takeIf { it.isNotBlank() } ?: "imported-project"
    return store.importFolder(name) { stage -> copyTree(root, stage) }
  }

  fun exportProject(name: String, uri: Uri): ProjectExportSummary {
    val output = context.contentResolver.openOutputStream(uri, "w")
      ?: throw RuntimeFailure(
        "projects",
        "Unable to write to the selected destination.",
        "Choose another file location and retry.",
      )
    return output.use { store.exportProject(name, it) }
  }

  private fun copyTree(source: DocumentFile, destination: File) {
    if (!destination.isDirectory && !destination.mkdirs()) {
      throw java.io.IOException("Unable to create directory: ${destination.absolutePath}")
    }
    val children = try {
      source.listFiles()
    } catch (e: SecurityException) {
      throw RuntimeFailure(
        "projects",
        "Could not read the selected folder: ${e.message ?: "permission denied"}",
        "Select the folder again from the system picker.",
        e,
      )
    }
    for (child in children) {
      val name = child.name
      if (name.isNullOrBlank() || name == "." || name == ".." || name.contains('/') || name.contains('\\')) {
        throw RuntimeFailure(
          "projects",
          "The selected folder contains an unsupported name: ${name ?: "(unnamed)"}",
          "Rename or remove that item, then import again.",
        )
      }
      val target = File(destination, name)
      if (target.exists()) {
        throw RuntimeFailure(
          "projects",
          "The selected folder contains duplicate entries named \"$name\".",
          "Rename one of the entries and import again.",
        )
      }
      when {
        child.isDirectory -> {
          if (!target.mkdirs()) {
            throw java.io.IOException("Unable to create directory: ${target.absolutePath}")
          }
          copyTree(child, target)
        }
        child.isFile -> {
          val input = context.contentResolver.openInputStream(child.uri)
            ?: throw java.io.IOException("Unable to open ${child.uri}")
          input.use { sourceStream ->
            FileOutputStream(target).use { output -> sourceStream.copyTo(output) }
          }
        }
      }
    }
  }
}
