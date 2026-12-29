package com.offline.filemanager.platform

import android.os.StatFs

data class StorageStats(
    val usedBytes: Long,
    val freeBytes: Long,
    val totalBytes: Long,
) {
    val usedFraction: Float
        get() = if (totalBytes > 0L) {
            (usedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
}

/** Read shared-storage usage through Android's StatFs API. */
fun readStorageStats(path: String): StorageStats? = try {
    val stat = StatFs(path)
    val total = stat.totalBytes
    val free = stat.availableBytes
    StorageStats(
        usedBytes = (total - free).coerceAtLeast(0L),
        freeBytes = free.coerceAtLeast(0L),
        totalBytes = total.coerceAtLeast(0L),
    )
} catch (_: Exception) {
    null
}
