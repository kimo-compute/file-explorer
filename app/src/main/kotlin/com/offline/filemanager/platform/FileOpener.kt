package com.offline.filemanager.platform

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import uniffi.rust_core.FileEntry
import java.io.File

/**
 * Hands files to external apps through a FileProvider content URI with a
 * temporary read grant. Raw filesystem paths never leave the app.
 */
object FileOpener {
    private const val APK_MIME_TYPE = "application/vnd.android.package-archive"

    fun open(context: Context, entry: FileEntry) {
        if (entry.name.endsWith(".apk", ignoreCase = true)) {
            installApk(context, entry.path)
            return
        }
        val uri = uriFor(context, entry.path)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeTypeFor(entry.name))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Open with"))
    }

    /**
     * Launches the system package installer for an APK. The installer needs an
     * explicit read grant on the FileProvider URI; a chooser alone can drop the
     * grant, which makes the installer silently do nothing.
     */
    private fun installApk(context: Context, path: String) {
        val uri = uriFor(context, path)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME_TYPE)
            clipData = ClipData.newRawUri("apk", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val handlers = context.packageManager.queryIntentActivities(
            intent,
            PackageManager.MATCH_DEFAULT_ONLY,
        )
        for (handler in handlers) {
            context.grantUriPermission(
                handler.activityInfo.packageName,
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        context.startActivity(intent)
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
