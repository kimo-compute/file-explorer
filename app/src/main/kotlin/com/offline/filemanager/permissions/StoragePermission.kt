package com.offline.filemanager.permissions

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import android.widget.Toast

fun hasStoragePermission(): Boolean = Environment.isExternalStorageManager()

/**
 * Opens the per-app "All files access" settings screen. Falls back to the
 * global list screen if the device does not support the per-app deep link.
 */
fun openStoragePermissionSettings(context: Context) {
    val appIntent = Intent(
        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
        Uri.parse("package:${context.packageName}"),
    )
    try {
        context.startActivity(appIntent)
        return
    } catch (_: Exception) {
        // Fall through to the global settings screen.
    }
    try {
        context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
    } catch (_: Exception) {
        Toast.makeText(context, "Unable to open storage settings", Toast.LENGTH_LONG).show()
    }
}
