package com.literate.novel.ui.viewmodel

import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.literate.novel.data.ComicItem
import com.literate.novel.data.ComicRepository
import com.literate.novel.data.ComicType
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Comic catalog screen in the singleton-to-ViewModel migration,
 * following Perpustakaan (see docs/architecture.md, "UI state
 * pattern"). The ViewModel owns the catalog screen state and talks
 * to the legacy [ComicRepository] singleton only through the
 * injected seams; the defaults are a strangler transition.
 *
 * Repository catalog fields are Compose snapshot state, so the
 * default [catalogChanges] seam bridges them into a Flow, matching
 * the recomposition the screen relied on pre-ViewModel. This
 * ViewModel is Activity-scoped, so search and filter state now
 * survive far tab jumps that used to dispose the screen's remember
 * state; the catalog itself was already repository-global.
 */
data class KomikCatalogSnapshot(
    val comics: List<ComicItem> = emptyList(),
    val isLoadingCatalog: Boolean = false,
    val isLoadingMore: Boolean = false,
    val hasMoreCatalog: Boolean = true
)

data class KomikUiState(
    val searchQuery: String = "",
    val selectedType: ComicType? = null,
    val selectedStatus: String = "Semua",
    val selectedGenre: String = "Semua",
    val showFilters: Boolean = false,
    val isActionLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val catalog: KomikCatalogSnapshot = KomikCatalogSnapshot()
)

class KomikViewModel(
    private val loadCatalog: suspend (
        typeFilter: ComicType?,
        query: String,
        genre: String,
        status: String,
        reset: Boolean,
        forceRefresh: Boolean
    ) -> Unit = { typeFilter, query, genre, status, reset, forceRefresh ->
        ComicRepository.loadCatalog(
            typeFilter = typeFilter,
            query = query,
            genre = genre,
            status = status,
            reset = reset,
            forceRefresh = forceRefresh
        )
    },
    private val catalogChanges: Flow<KomikCatalogSnapshot> = snapshotFlow {
        KomikCatalogSnapshot(
            comics = ComicRepository.comics,
            isLoadingCatalog = ComicRepository.isLoadingCatalog,
            isLoadingMore = ComicRepository.isLoadingMore,
            hasMoreCatalog = ComicRepository.hasMoreCatalog
        )
    }
) : ViewModel() {

    private val _uiState = MutableStateFlow(KomikUiState())
    val uiState: StateFlow<KomikUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null

    init {
        viewModelScope.launch {
            catalogChanges.collect { snapshot ->
                _uiState.update { it.copy(catalog = snapshot) }
            }
        }
        // The pre-ViewModel LaunchedEffect loaded on first
        // composition; creation is the equivalent entry point.
        scheduleLoad()
    }

    fun onSearchQueryChange(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        scheduleLoad()
    }

    fun onTypeSelected(type: ComicType?) {
        _uiState.update { it.copy(selectedType = type) }
        scheduleLoad()
    }

    fun onStatusSelected(status: String) {
        _uiState.update { it.copy(selectedStatus = status) }
        scheduleLoad()
    }

    fun onGenreSelected(genre: String) {
        _uiState.update { it.copy(selectedGenre = genre) }
        scheduleLoad()
    }

    fun onFiltersToggle() =
        _uiState.update { it.copy(showFilters = !it.showFilters) }

    fun onFiltersReset() {
        _uiState.update {
            it.copy(selectedStatus = "Semua", selectedGenre = "Semua")
        }
        scheduleLoad()
    }

    /** Pull-to-refresh always bypasses the catalog TTL. */
    fun onRefresh() {
        val state = _uiState.value
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true) }
            try {
                loadCatalog(
                    state.selectedType,
                    state.searchQuery.trim(),
                    state.selectedGenre,
                    state.selectedStatus,
                    true,
                    true
                )
            } finally {
                _uiState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    fun onLoadMore() {
        val state = _uiState.value
        viewModelScope.launch {
            loadCatalog(
                state.selectedType,
                state.searchQuery,
                state.selectedGenre,
                state.selectedStatus,
                false,
                false
            )
        }
    }

    /**
     * Debounced reset load, replicating the old LaunchedEffect:
     * a one-character query loads nothing, search waits longer
     * than a filter change, and a new key cancels the old load.
     */
    private fun scheduleLoad() {
        loadJob?.cancel()
        val state = _uiState.value
        val query = state.searchQuery.trim()
        if (query.length == 1) return
        loadJob = viewModelScope.launch {
            delay(if (query.isNotBlank()) 180 else 100)
            _uiState.update { it.copy(isActionLoading = true) }
            try {
                loadCatalog(
                    state.selectedType,
                    query,
                    state.selectedGenre,
                    state.selectedStatus,
                    true,
                    false
                )
            } finally {
                _uiState.update { it.copy(isActionLoading = false) }
            }
        }
    }
}
