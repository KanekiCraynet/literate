package com.literate.novel.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Remote catalog paging extracted verbatim from [NovelRepository]:
 * parallel provider fetch, dedupe against local titles, genre and
 * status filtering. The observable state lives here and
 * NovelRepository re-exposes it through delegating properties, so
 * UI reads keep tracking the same snapshot state.
 */
internal class RemoteCatalogLoader(
    private val applySavedState: (Novel) -> Novel,
    private val novelsProvider: () -> List<Novel>
) {
    private val novels: List<Novel> get() = novelsProvider()

    var remoteNovels by mutableStateOf<List<Novel>>(emptyList())
        internal set
    var remoteTotalCount by mutableStateOf(0)
        internal set
    var hasMoreRemote by mutableStateOf(true)
        internal set
    var isLoadingRemote by mutableStateOf(false)
        internal set
    var remoteError by mutableStateOf(false)
        internal set
    private var currentRemotePage = 0
    private var lastQueryKey = ""
    private var activeRequestId = 0

    suspend fun loadRemoteNovels(
        search: String,
        genre: String,
        status: String,
        reset: Boolean = false,
        forceReload: Boolean = false
    ) {
        // Gate version in the reuse key: results filtered while
        // locked must not answer after unlock (PR #146 review).
        val key = "$search|$genre|$status|gate:${AgeGate.gateVersion}"
        if (reset) {
            if (!forceReload && key == lastQueryKey && remoteNovels.isNotEmpty()) {
                isLoadingRemote = false
                return
            }
            lastQueryKey = key
            currentRemotePage = 0
            remoteNovels = emptyList()
            hasMoreRemote = true
            remoteError = false
        } else {
            if (isLoadingRemote || !hasMoreRemote) return
        }

        val myRequestId = ++activeRequestId
        isLoadingRemote = true
        remoteError = false
        try {
            val nextPage = currentRemotePage + 1
            val query = search.trim()
            val isSearch = query.isNotBlank()
            // Six replacement providers plus Syosetsu, in parallel
            // with a per-provider timeout: one slow source must not
            // stall the whole catalog.
            val pages = coroutineScope {
                val providerTasks = NovelProviders.all.map { provider ->
                    async {
                        withTimeoutOrNull(12000L) {
                            runCatching {
                                provider.fetchCatalog(nextPage, query)
                            }.getOrNull()
                        }
                    }
                }
                val syoTask = async {
                    withTimeoutOrNull(12000L) {
                        runCatching {
                            if (isSearch) {
                                if (nextPage == 1) {
                                    SyosetsuApi.searchNovels(query, limit = 8)
                                } else emptyList()
                            } else {
                                SyosetsuApi.fetchPopularNovels(
                                    page = nextPage, perPage = 20
                                )
                            }
                        }.getOrDefault(emptyList())
                    }
                }
                providerTasks.map { it.await() } to syoTask.await()
            }
            if (myRequestId != activeRequestId) return
            val providerPages = pages.first.filterNotNull()
            // A timed-out provider makes this page partial:
            // never let the reuse key answer a repeat search
            // with it as if complete (PR #146 review).
            if (pages.first.any { it == null } || pages.second == null) {
                lastQueryKey = ""
            }
            val syoNovels = pages.second.orEmpty()
            // Age gate: per-title adult signals and whole-gated
            // providers (LightNovelsAI) never enter the catalog
            // while locked (23 Dec 2026 audit).
            AgeGate.rememberAdultItems(
                (providerPages.flatMap { it.novels } + syoNovels)
                    .filter { it.isAdult }.map { it.id }
            )
            val mergedRemote = (providerPages.flatMap { it.novels } +
                syoNovels).filter {
                AgeGate.isAdult() || (!it.isAdult &&
                    !AgeGate.isAdultItem(it.id))
            }
            if (mergedRemote.isEmpty()) {
                // An all-adult page while locked must not end
                // pagination: later pages may hold open titles.
                currentRemotePage = nextPage
                hasMoreRemote = providerPages.any { it.hasNext } ||
                    (!isSearch && syoNovels.isNotEmpty())
                if (reset && !isSearch && !hasMoreRemote) {
                    remoteError = true
                }
                return
            }
            // Dedupe per title AND source: the same title from
            // two providers is two entries, never a silent swap
            // to whichever reports more chapters.
            fun dedupeKey(n: Novel) =
                SearchAliasHelper.normalize(n.title) + "|" +
                    n.originalLanguage.lowercase()
            val existingByNorm = remoteNovels
                .associateBy { dedupeKey(it) }
                .toMutableMap()
            // Only local rows eligible under the active
            // query/genre/status may suppress a remote row: a
            // placeholder-genre local copy is excluded by the
            // strict filter, so its refreshed remote twin must
            // survive (PR #152 review).
            val existingLocalTitles = eligibleLocalTitles(
                novels, query, genre, status
            ).map { dedupeKey(it) }.toSet()
            for (n in mergedRemote) {
                val normKey = dedupeKey(n)
                // Strict filter (user report 1 Jan 2027):
                // unknown genre/status titles belong under
                // "Semua" only, never inside a specific
                // genre/status result set.
                val matchGenre = genre == "Semua" ||
                    n.genres.any { it.equals(genre, ignoreCase = true) }
                val matchStatus = status == "Semua" ||
                    n.status.equals(status, ignoreCase = true)
                if (!matchGenre || !matchStatus) continue
                val prev = existingByNorm[normKey]
                if (prev != null) {
                    if (n.chapters > prev.chapters) {
                        existingByNorm[normKey] = applySavedState(n)
                    }
                } else if (normKey !in existingLocalTitles) {
                    existingByNorm[normKey] = applySavedState(n)
                }
            }
            remoteNovels = existingByNorm.values.toList()
            currentRemotePage = nextPage
            hasMoreRemote = providerPages.any { it.hasNext } ||
                (!isSearch && syoNovels.isNotEmpty())
            remoteTotalCount = remoteNovels.size
        } finally {
            if (myRequestId == activeRequestId) {
                isLoadingRemote = false
            }
        }
    }
}

/** Local rows that pass the same strict filter the UI applies. */
internal fun eligibleLocalTitles(
    novels: List<Novel>,
    query: String,
    genre: String,
    status: String
): List<Novel> {
    val aliases = SearchAliasHelper.getCuratedAliases(query)
    return novels.filter { novel ->
        // Rendered local rows must also clear combine's
        // title-score gate: an author-only match is dropped
        // there, so it must not suppress the remote twin.
        val matchesQuery = query.isBlank() || (
            aliases.any { q ->
                novel.title.contains(q, ignoreCase = true) ||
                    novel.author.contains(q, ignoreCase = true)
            } && SearchAliasHelper.scoreTitleMatch(
                novel.title, aliases
            ) >= 60
        )
        val matchesGenre = genre == "Semua" ||
            novel.genres.any { it.equals(genre, ignoreCase = true) }
        val matchesStatus = status == "Semua" ||
            novel.status.equals(status, ignoreCase = true)
        matchesQuery && matchesGenre && matchesStatus
    }
}
