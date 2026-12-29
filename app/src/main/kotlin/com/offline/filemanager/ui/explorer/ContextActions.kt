package com.offline.filemanager.ui.explorer

import uniffi.rust_core.FileEntry

/**
 * Capability-based contextual actions. Archive operations and batch actions
 * are mapped to handlers without redesigning the sheet.
 */
enum class ActionCapability {
    OPEN,
    SHARE,
    RENAME,
    COPY,
    MOVE,
    COMPRESS,
    CHECKSUM,
    PROPERTIES,
    DELETE,
    BROWSE_ARCHIVE,
    EXTRACT_HERE,
    EXTRACT_TO,
}

data class ContextAction(
    val capability: ActionCapability,
    val label: String,
)

fun isArchiveName(name: String): Boolean {
    val lower = name.lowercase()
    return lower.endsWith(".zip") ||
        lower.endsWith(".tar") ||
        lower.endsWith(".tar.gz") ||
        lower.endsWith(".tgz") ||
        lower.endsWith(".rar")
}

fun actionsFor(entry: FileEntry): List<ContextAction> = buildList {
    add(ContextAction(ActionCapability.OPEN, "Open"))
    if (!entry.isDir) {
        add(ContextAction(ActionCapability.SHARE, "Share"))
    }
    if (!entry.isDir && isArchiveName(entry.name)) {
        add(ContextAction(ActionCapability.BROWSE_ARCHIVE, "Browse archive"))
        add(ContextAction(ActionCapability.EXTRACT_HERE, "Extract here"))
        add(ContextAction(ActionCapability.EXTRACT_TO, "Extract to…"))
    }
    add(ContextAction(ActionCapability.RENAME, "Rename"))
    add(ContextAction(ActionCapability.COPY, "Copy"))
    add(ContextAction(ActionCapability.MOVE, "Move"))
    add(ContextAction(ActionCapability.COMPRESS, "Compress"))
    if (!entry.isDir) {
        add(ContextAction(ActionCapability.CHECKSUM, "Checksum"))
    }
    add(ContextAction(ActionCapability.PROPERTIES, "Properties"))
}
