package com.literate.novel.ui.viewmodel

import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.literate.novel.data.AgeGate
import com.literate.novel.data.ComicItem
import com.literate.novel.data.ComicRepository
import com.literate.novel.data.CATALOG_PAGE_SIZE
import com.literate.novel.data.CatalogWindow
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
    val visibleLimit: Int = CATALOG_PAGE_SIZE,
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
    },
    private val gateChanges: Flow<Int> = snapshotFlow {
        AgeGate.gateVersion
    }
) : ViewModel() {
    private val catalogWindow = CatalogWindow()

    private val _uiState = MutableStateFlow(KomikUiState())
    val uiState: StateFlow<KomikUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null
    private var refreshJob: Job? = null
    private var loadMoreJob: Job? = null

    init {
        viewModelScope.launch {
            catalogChanges.collect { snapshot ->
                _uiState.update { it.copy(catalog = snapshot) }
            }
        }
        // The pre-ViewModel LaunchedEffect loaded on first
        // composition; creation is the equivalent entry point.
        scheduleLoad()
        // Unlock/lock while the catalog screen is open must
        // reload by itself: the catalog key carries the gate
        // state, but nothing re-ran the load, so adult sources
        // stayed missing (or visible) until a manual refresh
        // (21 Dec 2026 re-check). The initial emission is the
        // state scheduleLoad already covers.
        viewModelScope.launch {
            var initial = true
            gateChanges.collect {
                if (initial) {
                    initial = false
                } else {
                    _uiState.update {
                        it.copy(visibleLimit = CATALOG_PAGE_SIZE)
                    }
                    scheduleLoad()
                }
            }
        }
    }

    fun onSearchQueryChange(query: String) {
        _uiState.update { it.copy(searchQuery = query, visibleLimit = CATALOG_PAGE_SIZE) }
        scheduleLoad()
    }

    /**
     * Screen (re-)entry: the Activity-scoped ViewModel survives
     * disposal, so init does not rerun on return. Route entry
     * through the normal debounced load so an empty result can
     * retry and expired catalog data is rechecked; the repository
     * TTL decides reuse, this never force-refreshes.
     */
    fun onScreenEntry() = scheduleLoad()

    // Unchanged selections must not reschedule: cancelling the
    // active load can strand cached rows as if fresh, and the old
    // keyed LaunchedEffect did not restart for an unchanged value.
    fun onTypeSelected(type: ComicType?) {
        if (_uiState.value.selectedType == type) return
        _uiState.update { it.copy(selectedType = type, visibleLimit = CATALOG_PAGE_SIZE) }
        scheduleLoad()
    }

    fun onStatusSelected(status: String) {
        if (_uiState.value.selectedStatus == status) return
        _uiState.update { it.copy(selectedStatus = status, visibleLimit = CATALOG_PAGE_SIZE) }
        scheduleLoad()
    }

    fun onGenreSelected(genre: String) {
        if (_uiState.value.selectedGenre == genre) return
        _uiState.update { it.copy(selectedGenre = genre, visibleLimit = CATALOG_PAGE_SIZE) }
        scheduleLoad()
    }

    fun onFiltersToggle() =
        _uiState.update { it.copy(showFilters = !it.showFilters) }

    fun onFiltersReset() {
        val state = _uiState.value
        if (state.selectedStatus == "Semua" &&
            state.selectedGenre == "Semua"
        ) return
        _uiState.update {
            it.copy(selectedStatus = "Semua", selectedGenre = "Semua", visibleLimit = CATALOG_PAGE_SIZE)
        }
        scheduleLoad()
    }

    /** Pull-to-refresh always bypasses the catalog TTL. */
    fun onRefresh() {
        // Supersede a debounced/running reset for the same state;
        // running both serialized two full fetches back to back.
        loadJob?.cancel()
        val state = _uiState.value
        refreshJob = viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true, visibleLimit = CATALOG_PAGE_SIZE) }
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
        // While a reset/refresh is debouncing or running, uiState
        // already holds the new filter but the list still belongs to
        // the old one; appending would mix pages from both. A second
        // load-more while one runs would fetch the same page twice.
        if (loadJob?.isActive == true ||
            refreshJob?.isActive == true ||
            loadMoreJob?.isActive == true
        ) return
        val state = _uiState.value
        // Reveal the next 30 already-loaded rows first; only
        // fetch a remote page once the window reaches the end
        // of what is loaded.
        _uiState.update {
            it.copy(visibleLimit = catalogWindow.next(it.visibleLimit, it.catalog.comics.size))
        }
        if (!catalogWindow.needsFetch(
                state.visibleLimit, state.catalog.comics.size
            )
        ) return
        loadMoreJob = viewModelScope.launch {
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
        // A filter/search change supersedes a refresh of the old state.
        refreshJob?.cancel()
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
