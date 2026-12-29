package com.offline.filemanager.platform

import android.os.Environment

/**
 * Resolves the primary shared internal storage root through Android APIs.
 * Never hardcode `/storage/emulated/0`.
 */
object StorageRoot {
    fun resolve(): String = Environment.getExternalStorageDirectory().absolutePath
}
