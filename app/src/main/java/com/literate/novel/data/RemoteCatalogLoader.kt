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
        val key = "$search|$genre|$status"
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
                    }.orEmpty()
                }
                providerTasks.map { it.await() } to syoTask.await()
            }
            if (myRequestId != activeRequestId) return
            val providerPages = pages.first.filterNotNull()
            val mergedRemote = providerPages.flatMap { it.novels } + pages.second
            if (mergedRemote.isEmpty()) {
                hasMoreRemote = false
                if (reset && !isSearch) remoteError = true
                return
            }
            val existingByNorm = remoteNovels
                .associateBy { SearchAliasHelper.normalize(it.title) }
                .toMutableMap()
            val existingLocalTitles = novels
                .map { SearchAliasHelper.normalize(it.title) }.toSet()
            for (n in mergedRemote) {
                val normKey = SearchAliasHelper.normalize(n.title)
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
                (!isSearch && pages.second.isNotEmpty())
            remoteTotalCount = remoteNovels.size
        } finally {
            if (myRequestId == activeRequestId) {
                isLoadingRemote = false
            }
        }
    }
}
