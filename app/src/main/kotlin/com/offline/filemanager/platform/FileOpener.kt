package com.offline.filemanager.platform

import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import uniffi.rust_core.FileEntry
import java.io.File

/**
 * Hands files to external apps through a FileProvider content URI with a
 * temporary read grant. Raw filesystem paths never leave the app.
 */
object FileOpener {
    fun open(context: Context, entry: FileEntry) {
        val uri = uriFor(context, entry.path)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeTypeFor(entry.name))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Open with"))
    }

    fun share(context: Context, entry: FileEntry) {
        val uri = uriFor(context, entry.path)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeTypeFor(entry.name)
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Share"))
    }

    private fun uriFor(context: Context, path: String) =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", File(path))

    fun mimeTypeFor(name: String): String {
        val trimmed = name.trimStart('.')
        val dot = trimmed.lastIndexOf('.')
        if (dot <= 0 || dot == trimmed.lastIndex) return "*/*"
        val ext = trimmed.substring(dot + 1).lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
    }
}
