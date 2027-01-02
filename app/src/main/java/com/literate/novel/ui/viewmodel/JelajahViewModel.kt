package com.literate.novel.ui.viewmodel

import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.literate.novel.data.CATALOG_PAGE_SIZE
import com.literate.novel.data.CatalogWindow
import com.literate.novel.data.Novel
import com.literate.novel.data.NovelRepository
import com.literate.novel.data.SearchAliasHelper
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Explore/catalog screen in the singleton-to-ViewModel migration,
 * following Komik (see docs/architecture.md, "UI state pattern").
 * Owns search/filter state and the debounced remote load that used
 * to run in a LaunchedEffect; talks to the legacy singleton only
 * through the injected seams. Activity-scoped, so search/filter
 * state survives tab jumps that used to dispose remember state
 * (same accepted change as KomikViewModel).
 */
data class JelajahCatalogSnapshot(
    val novels: List<Novel> = emptyList(),
    val remoteNovels: List<Novel> = emptyList(),
    val isLoadingRemote: Boolean = false,
    val remoteError: Boolean = false,
    val hasMoreRemote: Boolean = true
)

data class JelajahUiState(
    val searchQuery: String = "",
    val debouncedQuery: String = "",
    val selectedGenre: String = "Semua",
    val selectedStatus: String = "Semua",
    val showFilters: Boolean = false,
    val isActionLoading: Boolean = false,
    val visibleLimit: Int = CATALOG_PAGE_SIZE,
    val catalog: JelajahCatalogSnapshot = JelajahCatalogSnapshot(),
    val combinedNovels: List<Novel> = emptyList()
)

/** Pure local filter, identical to the pre-ViewModel remember. */
internal fun filterJelajahLocal(
    novels: List<Novel>,
    debouncedQuery: String,
    selectedGenre: String,
    selectedStatus: String
): List<Novel> {
    val aliases = SearchAliasHelper.getCuratedAliases(debouncedQuery)
    return novels.filter { novel ->
        val matchesQuery = debouncedQuery.isBlank() ||
            aliases.any { q ->
                novel.title.contains(q, ignoreCase = true) ||
                    novel.author.contains(q, ignoreCase = true)
            }
        // Strict: unknown genre/status must not leak into a
        // specific filter (user report 1 Jan 2027). Titles with
        // no stated genre appear under "Semua" only.
        val matchesGenre = selectedGenre == "Semua" ||
            novel.genres.any { it.equals(selectedGenre, ignoreCase = true) }
        val matchesStatus = selectedStatus == "Semua" ||
            novel.status.equals(selectedStatus, ignoreCase = true)
        matchesQuery && matchesGenre && matchesStatus
    }
}

/** Pure local+remote merge/rank, identical to the pre-ViewModel remember. */
internal fun combineJelajahNovels(
    filteredLocal: List<Novel>,
    remoteNovels: List<Novel>,
    debouncedQuery: String
): List<Novel> {
    val seen = HashSet<String>()
    // Remote rows arrive already matched by the providers /
    // RemoteCatalogLoader (query, genre, status). Re-filtering
    // them by local title score dropped provider matches whose
    // title is translated, aliased, or matched by author, so
    // remote rows keep their place; only local rows need the
    // score threshold. Score still orders the merged list.
    val aliases = if (debouncedQuery.isBlank()) emptyList()
        else SearchAliasHelper.getCuratedAliases(debouncedQuery)
    val merged = buildList {
        for (n in filteredLocal) {
            // Score gate before dedupe: an ineligible local
            // row (author-only match) must not claim the
            // title key and discard its remote twin.
            if (aliases.isNotEmpty() &&
                SearchAliasHelper.scoreTitleMatch(
                    n.title, aliases
                ) < 60
            ) continue
            val key = SearchAliasHelper.normalize(n.title)
            if (key.isNotBlank() && seen.add(key)) add(n to false)
        }
        for (n in remoteNovels) {
            val key = SearchAliasHelper.normalize(n.title)
            if (key.isNotBlank() && seen.add(key)) add(n to true)
        }
    }
    if (debouncedQuery.isBlank()) return merged.map { it.first }
    return merged
        .map { (n, isRemote) ->
            Triple(
                n,
                SearchAliasHelper.scoreTitleMatch(n.title, aliases),
                isRemote
            )
        }
        .filter { it.third || it.second >= 60 }
        .sortedByDescending { it.second }
        .map { it.first }
}

class JelajahViewModel(
    private val loadRemoteNovels: suspend (
        search: String,
        genre: String,
        status: String,
        reset: Boolean
    ) -> Unit = { search, genre, status, reset ->
        NovelRepository.loadRemoteNovels(
            search = search,
            genre = genre,
            status = status,
            reset = reset
        )
    },
    private val catalogChanges: Flow<JelajahCatalogSnapshot> = snapshotFlow {
        JelajahCatalogSnapshot(
            novels = NovelRepository.visibleLocalNovels(),
            remoteNovels = NovelRepository.remoteNovels,
            isLoadingRemote = NovelRepository.isLoadingRemote,
            remoteError = NovelRepository.remoteError,
            hasMoreRemote = NovelRepository.hasMoreRemote
        )
    }
) : ViewModel() {
    private val catalogWindow = CatalogWindow()

    private val _uiState = MutableStateFlow(JelajahUiState())
    val uiState: StateFlow<JelajahUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null
    private var loadGeneration = 0
    private var lastInitialGenre: String? = null

    init {
        viewModelScope.launch {
            catalogChanges.collect { snapshot ->
                _uiState.update { refreshCombined(it.copy(catalog = snapshot)) }
            }
        }
    }

    /**
     * Entry point replacing the old remember(initialGenre) +
     * LaunchedEffect pair: a changed initial genre resets the
     * genre/filter visibility, and every entry (re)runs the
     * debounced load exactly as the effect did on composition.
     */
    fun onInitialGenre(initialGenre: String) {
        if (initialGenre != lastInitialGenre) {
            lastInitialGenre = initialGenre
            _uiState.update {
                refreshCombined(
                    it.copy(
                        selectedGenre = initialGenre,
                        showFilters = initialGenre != "Semua"
                    )
                )
            }
        }
        scheduleLoad()
    }

    fun onSearchQueryChange(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        scheduleLoad()
    }

    fun onGenreSelected(genre: String) {
        _uiState.update { refreshCombined(it.copy(selectedGenre = genre)) }
        scheduleLoad()
    }

    fun onStatusSelected(status: String) {
        _uiState.update { refreshCombined(it.copy(selectedStatus = status)) }
        scheduleLoad()
    }

    fun onFiltersToggle() =
        _uiState.update { it.copy(showFilters = !it.showFilters) }

    fun onFiltersReset() {
        _uiState.update {
            refreshCombined(
                it.copy(selectedStatus = "Semua", selectedGenre = "Semua")
            )
        }
        scheduleLoad()
    }

    /** "Muat lebih banyak": widen the window, fetch if it outruns data. */
    fun onLoadMoreClick() {
        val state = _uiState.value
        val needsFetch = catalogWindow.needsFetch(
            state.visibleLimit, state.combinedNovels.size
        )
        _uiState.update {
            it.copy(
                visibleLimit = catalogWindow.next(
                    it.visibleLimit, it.combinedNovels.size
                )
            )
        }
        if (needsFetch) {
            viewModelScope.launch {
                loadRemoteNovels(
                    state.searchQuery,
                    state.selectedGenre,
                    state.selectedStatus,
                    false
                )
            }
        }
    }

    // Replicates the old LaunchedEffect(searchQuery, genre, status):
    // window resets at once, a 1-char query neither debounces nor
    // loads, otherwise debounce then load with the loading flag.
    // Cancelling the previous job matches effect relaunch.
    private fun scheduleLoad() {
        loadJob?.cancel()
        val generation = ++loadGeneration
        _uiState.update { it.copy(visibleLimit = CATALOG_PAGE_SIZE) }
        val state = _uiState.value
        val q = state.searchQuery.trim()
        if (q.length == 1) return
        loadJob = viewModelScope.launch {
            if (q.isNotBlank()) delay(180) else delay(100)
            _uiState.update {
                refreshCombined(
                    it.copy(debouncedQuery = q, isActionLoading = true)
                )
            }
            try {
                loadRemoteNovels(q, state.selectedGenre, state.selectedStatus, true)
            } finally {
                // A cancelled load unwinding late must not clear
                // its successor's loading flag.
                if (generation == loadGeneration) {
                    _uiState.update { it.copy(isActionLoading = false) }
                }
            }
        }
    }

    private fun refreshCombined(state: JelajahUiState): JelajahUiState =
        state.copy(
            combinedNovels = combineJelajahNovels(
                filterJelajahLocal(
                    state.catalog.novels,
                    state.debouncedQuery,
                    state.selectedGenre,
                    state.selectedStatus
                ),
                state.catalog.remoteNovels,
                state.debouncedQuery
            )
        )
}
