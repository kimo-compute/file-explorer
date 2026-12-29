package com.offline.filemanager.platform

import uniffi.rust_core.ArchiveCompression
import uniffi.rust_core.ArchiveEntry
import uniffi.rust_core.ArchiveFormat
import uniffi.rust_core.CancellationToken
import uniffi.rust_core.ChecksumAlgorithm
import uniffi.rust_core.ChecksumResult
import uniffi.rust_core.ChecksumVerification
import uniffi.rust_core.ConflictPolicy
import uniffi.rust_core.CoreCache
import uniffi.rust_core.ExtractionReport
import uniffi.rust_core.FileEntry
import uniffi.rust_core.OperationProgress
import uniffi.rust_core.SearchIndex
import uniffi.rust_core.SortKey
import uniffi.rust_core.computeChecksum as rustComputeChecksum
import uniffi.rust_core.copyPath as rustCopyPath
import uniffi.rust_core.createArchive as rustCreateArchive
import uniffi.rust_core.detectArchiveFormat as rustDetectArchiveFormat
import uniffi.rust_core.extractArchive as rustExtractArchive
import uniffi.rust_core.findArchiveConflicts as rustFindArchiveConflicts
import uniffi.rust_core.listArchiveEntries as rustListArchiveEntries
import uniffi.rust_core.createFile as rustCreateFile
import uniffi.rust_core.createFolder as rustCreateFolder
import uniffi.rust_core.deletePath as rustDeletePath
import uniffi.rust_core.movePath as rustMovePath
import uniffi.rust_core.newSearchIndex
import uniffi.rust_core.renameEntry as rustRenameEntry
import uniffi.rust_core.scanDirectory as rustScanDirectory
import uniffi.rust_core.sortEntries as rustSortEntries
import uniffi.rust_core.validateFilename as rustValidateFilename
import uniffi.rust_core.verifyChecksum as rustVerifyChecksum

/**
 * Direct-filesystem implementation backed by the Rust core.
 * All calls are blocking and must be invoked off the main thread.
 */
class RustFileSystemGateway(override val rootPath: String) : FileSystemGateway {
    // 32 recent directory listings: bounded memory, fast parent navigation.
    private val cache = CoreCache(32u)

    // Lazily created: full-storage discovery only happens when search is used.
    private val searchIndex: SearchIndex by lazy { newSearchIndex(MAX_SEARCH_ENTRIES) }

    override fun scanDirectory(path: String, token: CancellationToken): List<FileEntry> =
        rustScanDirectory(path, token)

    override fun sortEntries(
        entries: List<FileEntry>,
        key: SortKey,
        dirsFirst: Boolean,
    ): List<FileEntry> = rustSortEntries(entries, key, dirsFirst)

    override fun validateFilename(name: String) = rustValidateFilename(name)

    override fun createFolder(parent: String, name: String): FileEntry =
        rustCreateFolder(parent, name)

    override fun createFile(parent: String, name: String): FileEntry =
        rustCreateFile(parent, name)

    override fun renameEntry(parent: String, oldName: String, newName: String): FileEntry =
        rustRenameEntry(parent, oldName, newName)

    override fun deletePath(path: String, isDir: Boolean, token: CancellationToken) =
        rustDeletePath(path, isDir, token)

    override fun copyPath(
        source: String,
        destParent: String,
        token: CancellationToken,
    ): FileEntry = rustCopyPath(source, destParent, token)

    override fun movePath(
        source: String,
        destParent: String,
        token: CancellationToken,
    ): FileEntry = rustMovePath(source, destParent, token)

    override fun cacheGet(path: String): List<FileEntry>? = cache.get(path)

    override fun cachePut(path: String, entries: List<FileEntry>) = cache.put(path, entries)

    override fun cacheInvalidate(path: String) = cache.invalidate(path)

    override fun cacheClear() = cache.clear()

    override fun searchIndex(): SearchIndex = searchIndex

    override fun invalidateSearch() {
        searchIndex.clear()
    }

    override fun detectArchiveFormat(path: String): ArchiveFormat =
        rustDetectArchiveFormat(path)

    override fun listArchiveEntries(path: String, token: CancellationToken): List<ArchiveEntry> =
        rustListArchiveEntries(path, token)

    override fun createArchive(
        archivePath: String,
        sources: List<String>,
        format: ArchiveFormat,
        compression: ArchiveCompression,
        token: CancellationToken,
        progress: OperationProgress,
    ) = rustCreateArchive(archivePath, sources, format, compression, token, progress)

    override fun extractArchive(
        archivePath: String,
        destDir: String,
        policy: ConflictPolicy,
        password: String?,
        token: CancellationToken,
        progress: OperationProgress,
    ): ExtractionReport =
        rustExtractArchive(archivePath, destDir, policy, password, token, progress)

    override fun findArchiveConflicts(archivePath: String, destDir: String): List<String> =
        rustFindArchiveConflicts(archivePath, destDir)

    override fun computeChecksum(
        path: String,
        algorithm: ChecksumAlgorithm,
        token: CancellationToken,
        progress: OperationProgress,
    ): ChecksumResult = rustComputeChecksum(path, algorithm, token, progress)

    override fun verifyChecksum(
        path: String,
        algorithm: ChecksumAlgorithm,
        expected: String,
        token: CancellationToken,
        progress: OperationProgress,
    ): ChecksumVerification = rustVerifyChecksum(path, algorithm, expected, token, progress)

    private companion object {
        const val MAX_SEARCH_ENTRIES = 20_000u
    }
}
