package com.offline.filemanager.ui.explorer

import uniffi.rust_core.FileEntry

/**
 * Capability-based contextual actions. Future features (archive browsing,
 * extraction, viewers, checksums…) add a capability here and map it to a
 * handler without redesigning the sheet.
 */
enum class ActionCapability {
    OPEN,
    SHARE,
    RENAME,
    COPY,
    MOVE,
    PROPERTIES,
    DELETE,
    // Reserved for the future archive engine. Not shown yet.
    BROWSE_ARCHIVE,
    EXTRACT,
}

data class ContextAction(
    val capability: ActionCapability,
    val label: String,
)

fun actionsFor(entry: FileEntry): List<ContextAction> = buildList {
    add(ContextAction(ActionCapability.OPEN, "Open"))
    if (!entry.isDir) {
        add(ContextAction(ActionCapability.SHARE, "Share"))
    }
    add(ContextAction(ActionCapability.RENAME, "Rename"))
    add(ContextAction(ActionCapability.COPY, "Copy"))
    add(ContextAction(ActionCapability.MOVE, "Move"))
    add(ContextAction(ActionCapability.PROPERTIES, "Properties"))
}
