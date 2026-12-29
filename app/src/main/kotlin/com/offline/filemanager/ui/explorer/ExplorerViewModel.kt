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
import uniffi.rust_core.CancellationToken
import uniffi.rust_core.FileEntry
import uniffi.rust_core.RustCoreException
import uniffi.rust_core.SearchHit
import uniffi.rust_core.SortKey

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
