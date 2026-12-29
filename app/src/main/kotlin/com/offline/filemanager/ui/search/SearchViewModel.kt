package com.offline.filemanager.ui.search

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.offline.filemanager.FileManagerApp
import com.offline.filemanager.platform.FileSystemGateway
import com.offline.filemanager.ui.components.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.rust_core.CancellationToken
import uniffi.rust_core.RustCoreException
import uniffi.rust_core.SearchHit
import uniffi.rust_core.SearchIndex

data class SearchUiState(
    val query: String = "",
    val results: List<SearchHit> = emptyList(),
    val isSearching: Boolean = false,
    val discovering: Boolean = false,
    val discoveredCount: Int = 0,
    val indexComplete: Boolean = false,
    val truncated: Boolean = false,
    val error: String? = null,
)

/**
 * Session-scoped fuzzy search state.
 *
 * The full-storage discovery walk only starts when the search screen is
 * opened for the first time (or after the index was invalidated by a file
 * operation). It runs in Rust on the IO dispatcher, reports progress, and is
 * cancelled when the search screen closes. Queries are debounced and stale
 * searches are cancelled via a Rust cancellation token.
 */
class SearchViewModel(app: Application) : AndroidViewModel(app) {
    private val gateway: FileSystemGateway = (app as FileManagerApp).gateway
    private val index: SearchIndex by lazy { gateway.searchIndex() }

    private val _state = MutableStateFlow(SearchUiState())
    val state: StateFlow<SearchUiState> = _state.asStateFlow()

    private var discoverJob: Job? = null
    private var discoverToken: CancellationToken? = null
    private var progressJob: Job? = null
    private var queryJob: Job? = null
    private var searchJob: Job? = null
    private var searchToken: CancellationToken? = null
    private var discoverSeq = 0
    private var searchSeq = 0

    fun onScreenOpened() {
        ensureDiscovery()
    }

    fun onQueryChanged(query: String) {
        _state.update { it.copy(query = query) }
        queryJob?.cancel()
        if (query.isBlank()) {
            searchJob?.cancel()
            searchToken?.cancel()
            searchJob = null
            searchToken = null
            searchSeq++
            _state.update {
                it.copy(results = emptyList(), isSearching = false, error = null)
            }
            return
        }
        queryJob = viewModelScope.launch {
            delay(140)
            ensureDiscovery()
            runSearch(query)
        }
    }

    private fun ensureDiscovery() {
        if (discoverJob?.isActive == true) return
        val status = try {
            index.status()
        } catch (e: Throwable) {
            _state.update { it.copy(error = userMessage(e)) }
            return
        }
        if (status.complete) {
            _state.update {
                it.copy(
                    discovering = false,
                    discoveredCount = status.discovered.toInt(),
                    indexComplete = true,
                    truncated = status.truncated,
                )
            }
            return
        }

        val seq = ++discoverSeq
        val token = CancellationToken()
        discoverToken = token
        _state.update {
            it.copy(
                discovering = true,
                discoveredCount = 0,
                indexComplete = false,
                truncated = false,
                error = null,
            )
        }

        discoverJob = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    // Rust serialises clear/discover; a cancelled prior walk
                    // finishes before this fresh walk starts.
                    index.clear()
                    index.discover(gateway.rootPath, token)
                }
                if (seq != discoverSeq) return@launch
                val st = index.status()
                _state.update {
                    it.copy(
                        discovering = false,
                        discoveredCount = st.discovered.toInt(),
                        indexComplete = st.complete,
                        truncated = st.truncated,
                    )
                }
                val q = _state.value.query
                if (q.isNotBlank()) runSearch(q)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (seq != discoverSeq) return@launch
                if (e is RustCoreException.Cancelled) {
                    _state.update { it.copy(discovering = false) }
                } else {
                    _state.update {
                        it.copy(discovering = false, error = userMessage(e))
                    }
                }
            }
        }

        progressJob?.cancel()
        progressJob = viewModelScope.launch {
            while (isActive && seq == discoverSeq && discoverJob?.isActive == true) {
                delay(250)
                val st = try {
                    index.status()
                } catch (_: Throwable) {
                    continue
                }
                _state.update {
                    it.copy(
                        discoveredCount = st.discovered.toInt(),
                        indexComplete = st.complete,
                        truncated = st.truncated,
                    )
                }
                if (st.complete) break
            }
        }
    }

    private fun runSearch(query: String) {
        searchJob?.cancel()
        searchToken?.cancel()
        val seq = ++searchSeq
        val token = CancellationToken()
        searchToken = token
        searchJob = viewModelScope.launch {
            _state.update { it.copy(isSearching = true, error = null) }
            try {
                val hits = withContext(Dispatchers.Default) {
                    index.search(query, 200u, token)
                }
                if (seq == searchSeq && _state.value.query == query) {
                    _state.update { it.copy(results = hits, isSearching = false) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (seq != searchSeq) return@launch
                if (e is RustCoreException.Cancelled) {
                    _state.update { it.copy(isSearching = false) }
                } else {
                    _state.update {
                        it.copy(isSearching = false, error = userMessage(e))
                    }
                }
            }
        }
    }

    /** Cancel all active work when leaving the search screen. */
    fun onScreenClosed() {
        discoverSeq++
        searchSeq++
        discoverToken?.cancel()
        searchToken?.cancel()
        discoverJob?.cancel()
        progressJob?.cancel()
        queryJob?.cancel()
        searchJob?.cancel()
        discoverJob = null
        progressJob = null
        queryJob = null
        searchJob = null
        discoverToken = null
        searchToken = null
        _state.value = SearchUiState()
    }

    override fun onCleared() {
        discoverToken?.cancel()
        searchToken?.cancel()
        super.onCleared()
    }
}
