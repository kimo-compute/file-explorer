package com.offline.filemanager.platform

import uniffi.rust_core.ArchiveCompression
import uniffi.rust_core.ArchiveEntry
import uniffi.rust_core.ArchiveFormat
import uniffi.rust_core.CancellationToken
import uniffi.rust_core.ChecksumAlgorithm
import uniffi.rust_core.ChecksumResult
import uniffi.rust_core.ChecksumVerification
import uniffi.rust_core.ConflictPolicy
import uniffi.rust_core.ExtractionReport
import uniffi.rust_core.FileEntry
import uniffi.rust_core.OperationProgress
import uniffi.rust_core.SearchIndex
import uniffi.rust_core.SortKey

/**
 * Narrow boundary between the Android layer and the Rust filesystem core.
 *
 * Keeping this as an interface makes the storage backend replaceable
 * (for example with a Storage Access Framework adapter later) without
 * touching the UI or ViewModels.
 */
interface FileSystemGateway {
    val rootPath: String

    fun scanDirectory(path: String, token: CancellationToken): List<FileEntry>

    fun sortEntries(entries: List<FileEntry>, key: SortKey, dirsFirst: Boolean): List<FileEntry>

    fun validateFilename(name: String)

    fun createFolder(parent: String, name: String): FileEntry

    fun createFile(parent: String, name: String): FileEntry

    fun renameEntry(parent: String, oldName: String, newName: String): FileEntry

    fun deletePath(path: String, isDir: Boolean, token: CancellationToken)

    fun copyPath(source: String, destParent: String, token: CancellationToken): FileEntry

    fun movePath(source: String, destParent: String, token: CancellationToken): FileEntry

    fun cacheGet(path: String): List<FileEntry>?

    fun cachePut(path: String, entries: List<FileEntry>)

    fun cacheInvalidate(path: String)

    fun cacheClear()

    fun searchIndex(): SearchIndex

    /** Drop the session search collection after a filesystem mutation. */
    fun invalidateSearch()

    // Archive operations (all blocking; call from IO dispatcher).
    fun detectArchiveFormat(path: String): ArchiveFormat

    fun listArchiveEntries(path: String, token: CancellationToken): List<ArchiveEntry>

    fun createArchive(
        archivePath: String,
        sources: List<String>,
        format: ArchiveFormat,
        compression: ArchiveCompression,
        token: CancellationToken,
        progress: OperationProgress,
    )

    fun extractArchive(
        archivePath: String,
        destDir: String,
        policy: ConflictPolicy,
        password: String?,
        token: CancellationToken,
        progress: OperationProgress,
    ): ExtractionReport

    fun findArchiveConflicts(archivePath: String, destDir: String): List<String>

    // Checksum operations (blocking; call from IO dispatcher).
    fun computeChecksum(
        path: String,
        algorithm: ChecksumAlgorithm,
        token: CancellationToken,
        progress: OperationProgress,
    ): ChecksumResult

    fun verifyChecksum(
        path: String,
        algorithm: ChecksumAlgorithm,
        expected: String,
        token: CancellationToken,
        progress: OperationProgress,
    ): ChecksumVerification
}
