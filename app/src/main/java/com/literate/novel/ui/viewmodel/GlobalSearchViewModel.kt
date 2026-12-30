package com.literate.novel.ui.viewmodel

import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.literate.novel.data.AgeGate
import com.literate.novel.data.ComicItem
import com.literate.novel.data.ComicRepository
import com.literate.novel.data.Novel
import com.literate.novel.data.NovelRepository
import com.literate.novel.data.SearchAliasHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Global search in the singleton-to-ViewModel migration (see
 * docs/architecture.md, "UI state pattern"). Query and scope stay
 * hoisted in the caller; the screen forwards them here and this
 * ViewModel owns the debounced search that used to run in a
 * LaunchedEffect, plus the result cache that used to be a private
 * singleton object in the screen file. The cache now lives on the
 * Activity-scoped ViewModel, so it survives screen disposal just
 * like the object did, without being global state.
 */
/** Locked gate never sees adult titles, whatever pool they came from. */
internal fun gateVisibleNovels(
    novels: List<Novel>,
    adultUnlocked: Boolean
): List<Novel> = if (adultUnlocked) novels else novels.filter {
    !it.isAdult && !AgeGate.isAdultItem(it.id)
}

data class GlobalSearchUiState(
    val isSearching: Boolean = false,
    val novelResults: List<Novel> = emptyList(),
    val comicResults: List<ComicItem> = emptyList()
)

class GlobalSearchViewModel(
    private val localNovelPool: () -> List<Novel> = {
        (NovelRepository.visibleLocalNovels() + NovelRepository.remoteNovels)
            .distinctBy { it.id }
    },
    private val remoteNovels: () -> List<Novel> =
        { NovelRepository.remoteNovels },
    private val loadRemoteNovels: suspend (String) -> Unit = { search ->
        NovelRepository.loadRemoteNovels(
            search = search,
            genre = "Semua",
            status = "Semua",
            reset = true
        )
    },
    private val searchComics: suspend (String) -> List<ComicItem> = { query ->
        ComicRepository.searchComicsRanked(query, typeFilter = null)
    }
) : ViewModel() {

    private val _uiState = MutableStateFlow(GlobalSearchUiState())
    val uiState: StateFlow<GlobalSearchUiState> = _uiState.asStateFlow()

    private var searchJob: Job? = null
    private var searchGeneration = 0

    // LRU result caches, same bounds as the old screen-file object.
    private val novelCache = lruCache<List<Novel>>()
    private val comicCache = lruCache<List<ComicItem>>()

    private fun <T> lruCache(): LinkedHashMap<String, T> =
        object : LinkedHashMap<String, T>(16, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, T>?
            ): Boolean = size > MAX_CACHE_ENTRIES
        }

    private var lastQuery: String? = null
    private var lastScope: String = "Semua"

    init {
        // Age-gate change (verify/sign-out) changes which titles
        // may appear: cached results from the other gate state
        // must not answer, and the active query refreshes
        // (PR #145 review).
        viewModelScope.launch {
            var seen = AgeGate.gateVersion
            snapshotFlow { AgeGate.gateVersion }.collect { v ->
                if (v != seen) {
                    seen = v
                    novelCache.clear()
                    comicCache.clear()
                    lastQuery?.let { onSearchInputChanged(it, lastScope) }
                }
            }
        }
    }

    /** Replaces the old LaunchedEffect(query, scopeFilter). */
    fun onSearchInputChanged(query: String, scopeFilter: String) {
        lastQuery = query
        lastScope = scopeFilter
        searchJob?.cancel()
        val generation = ++searchGeneration
        searchJob = viewModelScope.launch { search(query, scopeFilter, generation) }
    }

    private suspend fun search(query: String, scopeFilter: String, generation: Int) {
        val q = query.trim()
        if (q.length < 2) {
            _uiState.value = GlobalSearchUiState()
            return
        }

        val includeNovels = scopeFilter == "Semua" || scopeFilter == "Novel"
        val includeComics = scopeFilter == "Semua" || scopeFilter == "Komik"
        val aliases = SearchAliasHelper.getCuratedAliases(q)
        val remoteQuery = aliases.firstOrNull() ?: q
        val cacheKey = SearchAliasHelper.normalize(remoteQuery) +
            "|gate:" + AgeGate.gateVersion

        val cachedNovels = if (includeNovels) novelCache[cacheKey] else emptyList()
        val cachedComics = if (includeComics) comicCache[cacheKey] else emptyList()

        val instantLocalNovels = if (includeNovels) {
            withContext(Dispatchers.Default) {
                val pool = gateVisibleNovels(localNovelPool(), AgeGate.isAdult())
                val seenTitles = HashSet<String>()
                pool.mapNotNull { n ->
                    val s = maxOf(
                        SearchAliasHelper.scoreTitleMatch(n.title, aliases),
                        if (aliases.any { a -> n.author.contains(a, ignoreCase = true) }) 120 else 0
                    )
                    if (s >= 60) n to s else null
                }
                    .sortedByDescending { it.second }
                    .map { it.first }
                    .filter { seenTitles.add(SearchAliasHelper.normalize(it.title)) }
                    .take(8)
            }
        } else emptyList()

        _uiState.update { state ->
            state.copy(
                novelResults = cachedNovels?.let { gateVisibleNovels(it, AgeGate.isAdult()) } ?: instantLocalNovels,
                comicResults = when {
                    cachedComics != null -> cachedComics
                    !includeComics -> emptyList()
                    else -> state.comicResults
                }
            )
        }

        if (cachedNovels != null && cachedComics != null) {
            _uiState.update { it.copy(isSearching = false) }
            return
        }

        delay(80)
        _uiState.update { it.copy(isSearching = true) }
        try {
            coroutineScope {
                if (includeNovels && cachedNovels == null) {
                    launch {
                        val remoteCompleted = withTimeoutOrNull(5500L) {
                            loadRemoteNovels(remoteQuery)
                            true
                        } ?: false
                        val merged = withContext(Dispatchers.Default) {
                            val seen = HashSet<String>()
                            val seenIds = HashSet<String>()
                            (instantLocalNovels + gateVisibleNovels(remoteNovels(), AgeGate.isAdult()))
                                .asSequence()
                                .map { n -> n to SearchAliasHelper.scoreTitleMatch(n.title, aliases) }
                                .filter { it.second >= 60 }
                                .sortedWith(
                                    compareByDescending<Pair<Novel, Int>> { it.second }
                                        .thenByDescending { it.first.chapters }
                                )
                                .map { it.first }
                                .filter {
                                    val k = SearchAliasHelper.canonicalGroupKey(it.title).ifBlank { SearchAliasHelper.normalize(it.title) }
                                    k.isNotBlank() && seenIds.add(it.id) && seen.add(k)
                                }
                                .take(8)
                                .toList()
                        }
                        // A timed-out load is partial: show it,
                        // never cache it as the complete answer.
                        if (remoteCompleted) novelCache[cacheKey] = merged
                        _uiState.update { it.copy(novelResults = merged) }
                    }
                }
                if (includeComics && cachedComics == null) {
                    launch {
                        val limit = if (remoteQuery.contains("umineko", ignoreCase = true)) 12 else 6
                        val comicResult = withTimeoutOrNull(3200L) {
                            searchComics(remoteQuery).take(limit)
                        }
                        val comics = comicResult.orEmpty().distinctBy { it.id }
                        if (comicResult != null) comicCache[cacheKey] = comics
                        _uiState.update { it.copy(comicResults = comics) }
                    }
                }
            }
        } catch (e: CancellationException) {
            // A newer query owns isSearching now; the old effect's
            // finally could clear the new search's spinner.
            throw e
        } finally {
            if (generation == searchGeneration) {
                _uiState.update { it.copy(isSearching = false) }
            }
        }
    }

    private companion object {
        const val MAX_CACHE_ENTRIES = 40
    }
}
