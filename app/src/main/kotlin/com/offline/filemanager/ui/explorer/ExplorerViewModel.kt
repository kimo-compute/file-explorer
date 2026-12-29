package com.offline.filemanager.ui.explorer

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.offline.filemanager.FileManagerApp
import com.offline.filemanager.platform.FileSystemGateway
import com.offline.filemanager.platform.StorageStats
import com.offline.filemanager.platform.readStorageStats
import com.offline.filemanager.ui.components.parentPath
import com.offline.filemanager.ui.components.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.rust_core.ArchiveCompression
import uniffi.rust_core.ArchiveEntry
import uniffi.rust_core.ArchiveFormat
import uniffi.rust_core.CancellationToken
import uniffi.rust_core.ChecksumAlgorithm
import uniffi.rust_core.ChecksumResult
import uniffi.rust_core.ChecksumVerification
import uniffi.rust_core.ConflictPolicy
import uniffi.rust_core.FileEntry
import uniffi.rust_core.OperationProgress
import uniffi.rust_core.RustCoreException
import uniffi.rust_core.SearchHit
import uniffi.rust_core.SortKey

data class OperationState(
    val title: String,
    val destination: String? = null,
    val progress: OperationProgress? = null,
    val token: CancellationToken = CancellationToken(),
    val processed: Int = 0,
    val total: Int = 0,
)

data class ExplorerUiState(
    val currentPath: String = "",
    val entries: List<FileEntry> = emptyList(),
    val sortKey: SortKey = SortKey.NAME_ASC,
    val showHidden: Boolean = false,
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val error: String? = null,
    val highlightedPath: String? = null,
    val operationInProgress: String? = null,
    val storageStats: StorageStats? = null,
    val selectedPaths: Set<String> = emptySet(),
    val operation: OperationState? = null,
    val notice: String? = null,
    val failureReport: String? = null,
)

/**
 * Owns explorer UI state and coordinates filesystem work on background
 * dispatchers. Rust scans and recursive operations receive a cancellation
 * token that is triggered whenever a newer request supersedes them.
 */
class ExplorerViewModel(app: Application) : AndroidViewModel(app) {
    private val gateway: FileSystemGateway = (app as FileManagerApp).gateway
    val rootPath: String get() = gateway.rootPath

    private val prefs = app.getSharedPreferences(PREFS_NAME, Application.MODE_PRIVATE)

    private fun savedSortKey(): SortKey {
        val name = prefs.getString(KEY_SORT_KEY, SortKey.NAME_ASC.name) ?: SortKey.NAME_ASC.name
        return runCatching { SortKey.valueOf(name) }.getOrDefault(SortKey.NAME_ASC)
    }

    private val _state = MutableStateFlow(
        ExplorerUiState(
            currentPath = gateway.rootPath,
            sortKey = savedSortKey(),
            showHidden = prefs.getBoolean(KEY_SHOW_HIDDEN, false),
        ),
    )
    val state: StateFlow<ExplorerUiState> = _state.asStateFlow()

    private var scanJob: Job? = null
    private var scanToken: CancellationToken? = null
    private var loadSeq = 0
    private var loaded = false
    private var statsLoaded = false
    private var rawEntries: List<FileEntry> = emptyList()

    /** Called when the explorer becomes visible. Loads Internal Storage on first use. */
    fun start() {
        loadStorageStats()
        if (loaded) return
        loaded = true
        loadDirectory(_state.value.currentPath)
    }

    private fun loadStorageStats() {
        if (statsLoaded) return
        statsLoaded = true
        viewModelScope.launch {
            val stats = withContext(Dispatchers.IO) { readStorageStats(gateway.rootPath) }
            _state.update { it.copy(storageStats = stats) }
        }
    }

    fun navigateTo(path: String, highlightPath: String? = null) {
        loaded = true
        loadDirectory(path, highlightPath)
    }

    fun navigateUp() {
        val root = rootPath
        val current = _state.value.currentPath
        if (current == root) return
        val parent = parentPath(current)
        val target = if (parent.startsWith(root)) parent else root
        loadDirectory(target)
    }

    fun openSearchHit(hit: SearchHit) {
        if (hit.isDir) {
            navigateTo(hit.path)
        } else {
            navigateTo(hit.parent, highlightPath = hit.path)
        }
    }

    fun refresh() {
        loadDirectory(_state.value.currentPath, _state.value.highlightedPath)
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    fun setSortKey(key: SortKey) {
        if (_state.value.sortKey == key) return
        prefs.edit().putString(KEY_SORT_KEY, key.name).apply()
        _state.update { it.copy(sortKey = key) }
        val raw = rawEntries
        val seq = loadSeq
        val showHidden = _state.value.showHidden
        viewModelScope.launch {
            val sorted = withContext(Dispatchers.Default) {
                visibleAndSorted(raw, key, showHidden)
            }
            if (seq == loadSeq) {
                _state.update { it.copy(entries = sorted) }
            }
        }
    }

    fun setShowHidden(show: Boolean) {
        if (_state.value.showHidden == show) return
        prefs.edit().putBoolean(KEY_SHOW_HIDDEN, show).apply()
        _state.update { it.copy(showHidden = show) }
        val raw = rawEntries
        val seq = loadSeq
        val sortKey = _state.value.sortKey
        viewModelScope.launch {
            val sorted = withContext(Dispatchers.Default) {
                visibleAndSorted(raw, sortKey, show)
            }
            if (seq == loadSeq) {
                _state.update { it.copy(entries = sorted) }
            }
        }
    }

    private fun visibleAndSorted(
        raw: List<FileEntry>,
        sortKey: SortKey,
        showHidden: Boolean,
    ): List<FileEntry> {
        val visible = if (showHidden) raw else raw.filterNot { it.name.startsWith(".") }
        return gateway.sortEntries(visible, sortKey, dirsFirst = true)
    }

    fun enterSelection(path: String) {
        _state.update { state ->
            if (state.selectedPaths.isEmpty()) state.copy(selectedPaths = setOf(path)) else state
        }
    }

    fun toggleSelection(path: String) {
        _state.update { state ->
            val next = state.selectedPaths.toMutableSet()
            if (!next.add(path)) next.remove(path)
            state.copy(selectedPaths = next)
        }
    }

    fun toggleSelectAll() {
        _state.update { state ->
            val all = state.entries.map { it.path }.toSet()
            val next = if (all.isNotEmpty() && state.selectedPaths.containsAll(all)) {
                emptySet()
            } else {
                all
            }
            state.copy(selectedPaths = next)
        }
    }

    fun clearSelection() {
        _state.update { it.copy(selectedPaths = emptySet()) }
    }

    fun clearNotice() {
        _state.update { it.copy(notice = null) }
    }

    fun dismissFailureReport() {
        _state.update { it.copy(failureReport = null) }
    }

    fun cancelOperation() {
        _state.value.operation?.token?.cancel()
    }

    fun createArchive(
        sources: List<FileEntry>,
        archiveName: String,
        format: ArchiveFormat,
        compression: ArchiveCompression,
    ) {
        if (sources.isEmpty()) return
        val name = archiveName.trim()
        if (name.isEmpty()) {
            _state.update { it.copy(notice = "Enter an archive name") }
            return
        }
        val directory = _state.value.currentPath
        val output = "${directory.trimEnd('/')}/$name"
        val token = CancellationToken()
        val progress = OperationProgress()
        _state.update {
            it.copy(
                selectedPaths = emptySet(),
                operation = OperationState(
                    title = "Creating $name",
                    destination = directory,
                    progress = progress,
                    token = token,
                ),
            )
        }
        viewModelScope.launch {
            val error = try {
                withContext(Dispatchers.IO) {
                    gateway.createArchive(
                        output,
                        sources.map { it.path },
                        format,
                        compression,
                        token,
                        progress,
                    )
                }
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                userMessage(e)
            }
            withContext(Dispatchers.IO) {
                gateway.cacheInvalidate(directory)
                gateway.invalidateSearch()
            }
            _state.update {
                it.copy(
                    operation = null,
                    notice = if (error == null) "Created $name" else error,
                )
            }
            refresh()
        }
    }

    fun extractArchive(
        archivePath: String,
        destDir: String,
        policy: ConflictPolicy,
        password: String? = null,
    ) {
        val name = archivePath.substringAfterLast('/')
        val token = CancellationToken()
        val progress = OperationProgress()
        _state.update {
            it.copy(
                operation = OperationState(
                    title = "Extracting $name",
                    destination = destDir,
                    progress = progress,
                    token = token,
                ),
            )
        }
        viewModelScope.launch {
            val result = try {
                Result.success(
                    withContext(Dispatchers.IO) {
                        gateway.extractArchive(archivePath, destDir, policy, password, token, progress)
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Result.failure(e)
            }
            withContext(Dispatchers.IO) {
                gateway.cacheInvalidate(destDir)
                gateway.invalidateSearch()
            }
            result.fold(
                onSuccess = { report ->
                    val parts = mutableListOf("Extracted ${report.extracted} file(s)")
                    if (report.skipped > 0uL) parts += "${report.skipped} skipped"
                    if (report.renamed > 0uL) parts += "${report.renamed} renamed"
                    _state.update {
                        it.copy(operation = null, notice = parts.joinToString(" · "))
                    }
                },
                onFailure = { e ->
                    _state.update {
                        it.copy(operation = null, notice = userMessage(e))
                    }
                },
            )
            refresh()
        }
    }

    fun findArchiveConflicts(
        archivePath: String,
        destDir: String,
        onResult: (List<String>?, String?) -> Unit,
    ) {
        viewModelScope.launch {
            try {
                val conflicts = withContext(Dispatchers.IO) {
                    gateway.findArchiveConflicts(archivePath, destDir)
                }
                onResult(conflicts, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                onResult(null, userMessage(e))
            }
        }
    }

    fun computeChecksum(
        entry: FileEntry,
        algorithm: ChecksumAlgorithm,
        token: CancellationToken,
        progress: OperationProgress,
        onResult: (ChecksumResult?, String?) -> Unit,
    ) {
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    gateway.computeChecksum(entry.path, algorithm, token, progress)
                }
                onResult(result, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                onResult(null, userMessage(e))
            }
        }
    }

    fun verifyChecksum(
        entry: FileEntry,
        algorithm: ChecksumAlgorithm,
        expected: String,
        token: CancellationToken,
        progress: OperationProgress,
        onResult: (ChecksumVerification?, String?) -> Unit,
    ) {
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    gateway.verifyChecksum(entry.path, algorithm, expected, token, progress)
                }
                onResult(result, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                onResult(null, userMessage(e))
            }
        }
    }

    fun listArchiveEntries(
        archivePath: String,
        onResult: (List<ArchiveEntry>?, String?) -> Unit,
    ) {
        viewModelScope.launch {
            try {
                val entries = withContext(Dispatchers.IO) {
                    gateway.listArchiveEntries(archivePath, CancellationToken())
                }
                onResult(entries, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                onResult(null, userMessage(e))
            }
        }
    }

    fun deleteEntries(entries: List<FileEntry>) {
        if (entries.isEmpty()) return
        val token = CancellationToken()
        _state.update {
            it.copy(
                selectedPaths = emptySet(),
                operation = OperationState(
                    title = "Deleting ${entries.size} item(s)",
                    token = token,
                    total = entries.size,
                ),
            )
        }
        viewModelScope.launch {
            val failures = mutableListOf<String>()
            var attempted = 0
            var processed = 0
            for (entry in entries) {
                if (token.isCancelled()) break
                attempted++
                try {
                    withContext(Dispatchers.IO) {
                        gateway.deletePath(entry.path, entry.isDir, token)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (e is RustCoreException.Cancelled) {
                        attempted--
                        break
                    }
                    failures += "${entry.name}: ${userMessage(e)}"
                }
                withContext(Dispatchers.IO) {
                    gateway.cacheInvalidate(parentPath(entry.path))
                    gateway.cacheInvalidate(entry.path)
                }
                processed++
                _state.update {
                    it.copy(operation = it.operation?.copy(processed = processed))
                }
            }
            withContext(Dispatchers.IO) { gateway.invalidateSearch() }
            val cancelled = token.isCancelled()
            val succeeded = attempted - failures.size
            val notice = when {
                cancelled -> if (succeeded > 0) "Stopped after deleting $succeeded item(s)" else "Operation cancelled"
                failures.isEmpty() -> "Deleted ${entries.size} item(s)"
                else -> "Deleted $succeeded of ${entries.size} items"
            }
            _state.update {
                it.copy(
                    operation = null,
                    notice = notice,
                    failureReport = if (failures.isEmpty()) null else failures.joinToString("\n"),
                )
            }
            refresh()
        }
    }

    fun moveEntries(entries: List<FileEntry>, destParent: String) {
        if (entries.isEmpty()) return
        val token = CancellationToken()
        _state.update {
            it.copy(
                selectedPaths = emptySet(),
                operation = OperationState(
                    title = "Moving ${entries.size} item(s)",
                    destination = destParent,
                    token = token,
                    total = entries.size,
                ),
            )
        }
        viewModelScope.launch {
            val failures = mutableListOf<String>()
            var attempted = 0
            var processed = 0
            val sourceParents = entries.map { parentPath(it.path) }.toMutableSet()
            for (entry in entries) {
                if (token.isCancelled()) break
                attempted++
                try {
                    withContext(Dispatchers.IO) {
                        gateway.movePath(entry.path, destParent, token)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (e is RustCoreException.Cancelled) {
                        attempted--
                        break
                    }
                    failures += "${entry.name}: ${userMessage(e)}"
                }
                withContext(Dispatchers.IO) {
                    gateway.cacheInvalidate(parentPath(entry.path))
                    gateway.cacheInvalidate(entry.path)
                }
                processed++
                _state.update {
                    it.copy(operation = it.operation?.copy(processed = processed))
                }
            }
            withContext(Dispatchers.IO) {
                sourceParents.forEach { gateway.cacheInvalidate(it) }
                gateway.cacheInvalidate(destParent)
                gateway.invalidateSearch()
            }
            val cancelled = token.isCancelled()
            val succeeded = attempted - failures.size
            val notice = when {
                cancelled -> if (succeeded > 0) "Stopped after moving $succeeded item(s)" else "Operation cancelled"
                failures.isEmpty() -> "Moved ${entries.size} item(s)"
                else -> "Moved $succeeded of ${entries.size} items"
            }
            _state.update {
                it.copy(
                    operation = null,
                    notice = notice,
                    failureReport = if (failures.isEmpty()) null else failures.joinToString("\n"),
                )
            }
            refresh()
        }
    }

    private fun loadDirectory(path: String, highlightPath: String? = null) {
        scanJob?.cancel()
        scanToken?.cancel()
        val token = CancellationToken()
        scanToken = token
        val seq = ++loadSeq
        rawEntries = emptyList()

        _state.update {
            it.copy(
                currentPath = path,
                entries = emptyList(),
                isLoading = true,
                isRefreshing = false,
                error = null,
                highlightedPath = highlightPath,
                selectedPaths = if (it.currentPath == path) it.selectedPaths else emptySet(),
            )
        }

        scanJob = viewModelScope.launch {
            val cached = withContext(Dispatchers.IO) { gateway.cacheGet(path) }
            if (seq != loadSeq) return@launch

            if (cached != null) {
                rawEntries = cached
                val sortKey = _state.value.sortKey
                val showHidden = _state.value.showHidden
                val sorted = withContext(Dispatchers.Default) {
                    visibleAndSorted(cached, sortKey, showHidden)
                }
                if (seq != loadSeq) return@launch
                _state.update {
                    it.copy(
                        entries = sorted,
                        isLoading = false,
                        isRefreshing = true,
                        highlightedPath = highlightPath,
                    )
                }
            }

            try {
                val raw = withContext(Dispatchers.IO) {
                    val scanned = gateway.scanDirectory(path, token)
                    gateway.cachePut(path, scanned)
                    scanned
                }
                if (seq != loadSeq) return@launch
                rawEntries = raw
                val sortKey = _state.value.sortKey
                val showHidden = _state.value.showHidden
                val sorted = withContext(Dispatchers.Default) {
                    visibleAndSorted(raw, sortKey, showHidden)
                }
                if (seq != loadSeq) return@launch
                _state.update {
                    it.copy(
                        entries = sorted,
                        isLoading = false,
                        isRefreshing = false,
                        error = null,
                        highlightedPath = highlightPath,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (seq != loadSeq) return@launch
                if (e is RustCoreException.Cancelled) {
                    _state.update { it.copy(isLoading = false, isRefreshing = false) }
                    return@launch
                }
                val message = userMessage(e)
                if (cached != null) {
                    _state.update {
                        it.copy(isLoading = false, isRefreshing = false, error = message)
                    }
                } else {
                    _state.update {
                        it.copy(
                            entries = emptyList(),
                            isLoading = false,
                            isRefreshing = false,
                            error = message,
                        )
                    }
                }
            }
        }
    }

    fun createFolder(name: String, onResult: (String?) -> Unit) {
        val parent = _state.value.currentPath
        runMutation(
            label = "Creating folder…",
            onResult = onResult,
            block = {
                gateway.validateFilename(name)
                gateway.createFolder(parent, name)
            },
            paths = { listOf(parent) },
        )
    }

    fun createFile(name: String, onResult: (String?) -> Unit) {
        val parent = _state.value.currentPath
        runMutation(
            label = "Creating file…",
            onResult = onResult,
            block = {
                gateway.validateFilename(name)
                gateway.createFile(parent, name)
            },
            paths = { listOf(parent) },
        )
    }

    fun renameEntry(entry: FileEntry, newName: String, onResult: (String?) -> Unit) {
        val parent = parentPath(entry.path)
        runMutation(
            label = "Renaming…",
            onResult = onResult,
            extraInvalidate = {
                val highlighted = _state.value.highlightedPath
                if (highlighted == entry.path) {
                    _state.update { it.copy(highlightedPath = null) }
                }
            },
            block = {
                gateway.validateFilename(newName)
                gateway.renameEntry(parent, entry.name, newName)
            },
            paths = { listOf(parent) },
        )
    }

    fun deleteEntry(entry: FileEntry, onResult: (String?) -> Unit) {
        val parent = parentPath(entry.path)
        val token = CancellationToken()
        runMutation(
            label = "Deleting…",
            onResult = onResult,
            extraInvalidate = {
                if (_state.value.highlightedPath == entry.path) {
                    _state.update { it.copy(highlightedPath = null) }
                }
            },
            block = { gateway.deletePath(entry.path, entry.isDir, token) },
            paths = { listOf(parent, entry.path) },
        )
    }

    fun copyEntry(source: FileEntry, destParent: String, onResult: (String?) -> Unit) {
        val sourceParent = parentPath(source.path)
        val token = CancellationToken()
        runMutation(
            label = "Copying…",
            onResult = onResult,
            block = { gateway.copyPath(source.path, destParent, token) },
            paths = { listOf(sourceParent, destParent) },
        )
    }

    fun moveEntry(source: FileEntry, destParent: String, onResult: (String?) -> Unit) {
        val sourceParent = parentPath(source.path)
        val token = CancellationToken()
        runMutation(
            label = "Moving…",
            onResult = onResult,
            block = { gateway.movePath(source.path, destParent, token) },
            paths = { listOf(sourceParent, destParent) },
        )
    }

    private fun <T> runMutation(
        label: String,
        onResult: (String?) -> Unit,
        extraInvalidate: () -> Unit = {},
        block: () -> T,
        paths: (T) -> List<String>,
    ) {
        viewModelScope.launch {
            _state.update { it.copy(operationInProgress = label) }
            val result = try {
                Result.success(withContext(Dispatchers.IO) { block() })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Result.failure(e)
            }
            _state.update { it.copy(operationInProgress = null) }
            result.fold(
                onSuccess = { value ->
                    val invalid = paths(value)
                    withContext(Dispatchers.IO) {
                        invalid.forEach { gateway.cacheInvalidate(it) }
                        gateway.invalidateSearch()
                    }
                    extraInvalidate()
                    onResult(null)
                    refresh()
                },
                onFailure = { onResult(userMessage(it)) },
            )
        }
    }

    fun listFolders(path: String, onResult: (List<FileEntry>?, String?) -> Unit) {
        viewModelScope.launch {
            val token = CancellationToken()
            val result = try {
                Result.success(withContext(Dispatchers.IO) {
                    val all = gateway.scanDirectory(path, token)
                    val dirs = all.filter { it.isDir }
                    gateway.sortEntries(dirs, SortKey.NAME_ASC, dirsFirst = false)
                })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Result.failure(e)
            }
            result.fold(
                onSuccess = { onResult(it, null) },
                onFailure = { onResult(null, userMessage(it)) },
            )
        }
    }

    fun onPermissionRevoked() {
        scanJob?.cancel()
        scanToken?.cancel()
        scanJob = null
        scanToken = null
        loadSeq++
        rawEntries = emptyList()
        loaded = false
        statsLoaded = false
        // Keep the user's saved view preferences across a permission reset.
        _state.value.operation?.token?.cancel()
        _state.value = ExplorerUiState(
            currentPath = gateway.rootPath,
            sortKey = _state.value.sortKey,
            showHidden = _state.value.showHidden,
        )
    }

    override fun onCleared() {
        scanToken?.cancel()
        super.onCleared()
    }

    private companion object {
        const val PREFS_NAME = "explorer_prefs"
        const val KEY_SORT_KEY = "sort_key"
        const val KEY_SHOW_HIDDEN = "show_hidden"
    }
}
