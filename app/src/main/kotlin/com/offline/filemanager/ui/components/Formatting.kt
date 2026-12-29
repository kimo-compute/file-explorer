package com.offline.filemanager.ui.components

import uniffi.rust_core.FileCategory
import uniffi.rust_core.FileEntry
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun formatSize(bytes: ULong): String {
    if (bytes < 1024uL) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = -1
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    val pattern = if (value >= 100.0) "%.0f %s" else "%.1f %s"
    return String.format(Locale.getDefault(), pattern, value, units[unit])
}

fun formatGigabytes(bytes: Long): String {
    val gb = bytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
    return String.format(Locale.getDefault(), "%.1f GB", gb)
}

fun formatDate(epochSeconds: Long): String {
    if (epochSeconds <= 0L) return "Unknown"
    return SimpleDateFormat("MMM d, yyyy, HH:mm", Locale.getDefault())
        .format(Date(epochSeconds * 1000L))
}

fun categoryLabel(category: FileCategory): String = when (category) {
    FileCategory.FOLDER -> "Folder"
    FileCategory.IMAGE -> "Image"
    FileCategory.DOCUMENT -> "Document"
    FileCategory.AUDIO -> "Audio"
    FileCategory.VIDEO -> "Video"
    FileCategory.ARCHIVE -> "Archive"
    FileCategory.SOURCE -> "Source code"
    FileCategory.TEXT -> "Text"
    FileCategory.ANDROID_PACKAGE -> "Android package"
    FileCategory.UNKNOWN -> "File"
}

fun secondaryInfo(entry: FileEntry): String =
    if (entry.isDir) "Folder"
    else "${formatSize(entry.size)} · ${categoryLabel(entry.category)}"

/** Minimal path label relative to the resolved storage root. */
fun displayPath(path: String, root: String): String {
    if (path == root) return "Internal storage"
    val relative = path.removePrefix(root).trimStart('/')
    return if (relative.isEmpty()) "Internal storage" else "Internal storage/$relative"
}

fun folderName(path: String, root: String): String {
    if (path == root) return "Internal storage"
    val trimmed = path.trimEnd('/')
    val idx = trimmed.lastIndexOf('/')
    return if (idx >= 0 && idx < trimmed.lastIndex) trimmed.substring(idx + 1) else "Internal storage"
}

fun parentPath(path: String): String {
    val trimmed = path.trimEnd('/')
    val idx = trimmed.lastIndexOf('/')
    return if (idx <= 0) "/" else trimmed.substring(0, idx)
}

fun sortLabel(key: uniffi.rust_core.SortKey): String = when (key) {
    uniffi.rust_core.SortKey.NAME_ASC -> "Name A–Z"
    uniffi.rust_core.SortKey.NAME_DESC -> "Name Z–A"
    uniffi.rust_core.SortKey.MODIFIED_NEWEST_FIRST -> "Newest first"
    uniffi.rust_core.SortKey.MODIFIED_OLDEST_FIRST -> "Oldest first"
    uniffi.rust_core.SortKey.SIZE_LARGEST_FIRST -> "Largest first"
    uniffi.rust_core.SortKey.SIZE_SMALLEST_FIRST -> "Smallest first"
    uniffi.rust_core.SortKey.FILE_TYPE -> "File type"
    uniffi.rust_core.SortKey.EXTENSION -> "Extension"
}

fun sortShortLabel(key: uniffi.rust_core.SortKey): String = when (key) {
    uniffi.rust_core.SortKey.NAME_ASC, uniffi.rust_core.SortKey.NAME_DESC -> "Name"
    uniffi.rust_core.SortKey.MODIFIED_NEWEST_FIRST,
    uniffi.rust_core.SortKey.MODIFIED_OLDEST_FIRST -> "Date"
    uniffi.rust_core.SortKey.SIZE_LARGEST_FIRST,
    uniffi.rust_core.SortKey.SIZE_SMALLEST_FIRST -> "Size"
    uniffi.rust_core.SortKey.FILE_TYPE -> "Type"
    uniffi.rust_core.SortKey.EXTENSION -> "Ext"
}

fun userMessage(error: Throwable): String = when (error) {
    is uniffi.rust_core.RustCoreException.NotFound -> "This item no longer exists"
    is uniffi.rust_core.RustCoreException.PermissionDenied -> "Permission denied"
    is uniffi.rust_core.RustCoreException.Cancelled -> "Operation cancelled"
    is uniffi.rust_core.RustCoreException.InvalidName -> error.v1
    is uniffi.rust_core.RustCoreException.AlreadyExists -> "An item with that name already exists"
    is uniffi.rust_core.RustCoreException.NotADirectory -> "That location is not a folder"
    is uniffi.rust_core.RustCoreException.NotAFile -> "Only regular files can be hashed"
    is uniffi.rust_core.RustCoreException.InvalidChecksum -> "Invalid checksum: ${error.v1}"
    is uniffi.rust_core.RustCoreException.FileChanged -> "The file changed while it was being hashed"
    is uniffi.rust_core.RustCoreException.LimitReached -> "Storage limit reached"
    is uniffi.rust_core.RustCoreException.Archive -> error.v1
    is uniffi.rust_core.RustCoreException.PasswordProtected -> "This archive is password protected"
    is uniffi.rust_core.RustCoreException.UnsafeArchive -> "Unsafe archive entry blocked"
    is uniffi.rust_core.RustCoreException.Io -> error.v1
    else -> error.message ?: "Something went wrong"
}
