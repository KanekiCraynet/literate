package com.literate.novel.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

object ComicRepository {

    // Live Keiyoushi Extensions (Komiku ID) catalog + curated fallback
    var comics by mutableStateOf<List<ComicItem>>(emptyList())
        private set

    var isLoadingCatalog by mutableStateOf(false)
        private set

    var isLoadingMore by mutableStateOf(false)
        private set

    var hasMoreCatalog by mutableStateOf(true)
        private set

    private var currentPage = 0
    private var lastQueryKey = ""
    private var activeReqId = 0

    private val loadingDetails = mutableStateMapOf<String, Boolean>()
    private val comicLookup = mutableMapOf<String, ComicItem>()

    var comicBookshelves by mutableStateOf(GuestStorage.loadComicBookshelves())
        private set

    init {
        for (c in GuestStorage.loadBookmarkedComicMetas()) {
            comicLookup.putIfAbsent(c.id, c)
        }
    }

    fun getComicBookshelf(comicId: String): BookshelfType? = comicBookshelves[comicId]

    fun updateComicBookshelf(comic: ComicItem, shelf: BookshelfType?) {
        comicLookup[comic.id] = comic
        val next = comicBookshelves.toMutableMap()
        if (shelf == null) next.remove(comic.id) else {
            next[comic.id] = shelf
            GuestStorage.saveBookmarkedComicMeta(comic)
        }
        comicBookshelves = next
        GuestStorage.saveComicBookshelves(next)
        SupabaseSync.pushCollectionItem("comic", comic.id, comic.title, comic.coverUrl, shelf)
    }

    fun updateComicReadingProgress(
        comic: ComicItem,
        currentChapter: Int,
        totalChapters: Int,
        isChapterFinished: Boolean
    ) {
        val safeTotal = totalChapters.coerceAtLeast(1)
        val safeCur = currentChapter.coerceIn(1, safeTotal)
        GuestStorage.saveComicProgressEntry(
            GuestStorage.ComicProgressEntry(
                comicId = comic.id,
                title = comic.title,
                coverUrl = comic.coverUrl,
                currentChapter = safeCur,
                totalChapters = safeTotal,
                path = comic.path,
                updatedAt = System.currentTimeMillis()
            )
        )
        SupabaseSync.pushReadingProgress("comic", comic.id, safeCur, safeTotal)

        val currentShelf = getComicBookshelf(comic.id)
        val isLastChapter = safeCur >= safeTotal
        val newShelf = when {
            isLastChapter && isChapterFinished -> BookshelfType.READ
            currentShelf == BookshelfType.READ && isLastChapter -> BookshelfType.READ
            else -> BookshelfType.CURRENTLY_READING
        }
        if (currentShelf != newShelf) {
            updateComicBookshelf(comic, newShelf)
        }
    }

    fun getBookmarkedComics(shelf: BookshelfType): List<ComicItem> {
        val ids = comicBookshelves.filterValues { it == shelf }.keys
        return ids.mapNotNull { getComicById(it) }
    }

    fun clearLocalCollections() {
        comicBookshelves = emptyMap()
        comicLookup.clear()
        GuestStorage.saveComicBookshelves(emptyMap())
    }

    fun applyCloudCollections(items: List<ComicItem>, shelves: Map<String, BookshelfType>) {
        for (c in items) {
            comicLookup.putIfAbsent(c.id, c)
            if (shelves.containsKey(c.id)) {
                GuestStorage.saveBookmarkedComicMeta(c)
            }
        }
        comicBookshelves = shelves
        GuestStorage.saveComicBookshelves(shelves)
    }

    fun applyCloudReadingProgress(entries: List<GuestStorage.ComicProgressEntry>) {
        for (entry in entries) {
            ensureComicRegistered(entry)
            GuestStorage.saveComicProgressEntry(entry)
        }
    }

    fun isLoadingDetail(comicId: String): Boolean = loadingDetails[comicId] == true

    fun getComicById(id: String): ComicItem? =
        comics.find { it.id == id } ?: comicLookup[id]

    fun registerComics(items: List<ComicItem>) {
        for (c in items) comicLookup[c.id] = c
    }

    fun ensureComicRegistered(entry: GuestStorage.ComicProgressEntry) {
        if (getComicById(entry.comicId) == null && entry.path.isNotBlank()) {
            val type = when {
                entry.path.contains("manhwa", ignoreCase = true) -> ComicType.MANHWA
                entry.path.contains("webtoon", ignoreCase = true) || entry.path.contains("manhua", ignoreCase = true) -> ComicType.WEBTOON
                else -> ComicType.MANGA
            }
            comicLookup[entry.comicId] = ComicItem(
                id = entry.comicId,
                title = entry.title,
                type = type,
                path = entry.path,
                coverUrl = entry.coverUrl,
                status = "Ongoing",
                genres = emptyList(),
                estimatedChapters = entry.totalChapters
            )
        }
    }

    suspend fun searchComicsRanked(
        query: String,
        typeFilter: ComicType? = null
    ): List<ComicItem> = withContext(Dispatchers.Default) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return@withContext emptyList()

        var variants = SearchAliasHelper.getCuratedAliases(trimmed)
        val primaryQuery = variants.firstOrNull() ?: trimmed

        var rawAll = coroutineScope {
            val isUmineko = primaryQuery.contains("umineko", ignoreCase = true) ||
                trimmed.contains("umineko", ignoreCase = true)
            val tasks = when {
                isUmineko -> listOf(
                    async { withTimeoutOrNull(2500L) { MangaPillApi.searchComics("Umineko", typeFilter, page = 1) }.orEmpty() }
                )
                typeFilter == ComicType.WEBTOON -> listOf(
                    async { withTimeoutOrNull(1400L) { WurmzApi.searchComics(primaryQuery, typeFilter) }.orEmpty() },
                    async { withTimeoutOrNull(1400L) { WebtoonsIdApi.fetchCatalog(page = 1, query = primaryQuery) }.orEmpty() }
                )
                typeFilter == ComicType.MANHWA -> listOf(
                    async { withTimeoutOrNull(1400L) { WurmzApi.searchComics(primaryQuery, typeFilter) }.orEmpty() },
                    async { withTimeoutOrNull(1400L) { KomikIndoApi.searchComics(primaryQuery, typeFilter) }.orEmpty() }
                )
                typeFilter == ComicType.MANGA -> listOf(
                    async { withTimeoutOrNull(1400L) { KomikIndoApi.searchComics(primaryQuery, typeFilter) }.orEmpty() },
                    async { withTimeoutOrNull(1400L) { KeiyoushiComicApi.fetchCatalog(typeFilter, page = 1, query = primaryQuery) }.orEmpty() }
                )
                else -> listOf(
                    async { withTimeoutOrNull(1400L) { WurmzApi.searchComics(primaryQuery, null) }.orEmpty() },
                    async { withTimeoutOrNull(1400L) { KomikIndoApi.searchComics(primaryQuery, null) }.orEmpty() },
                    async { withTimeoutOrNull(1400L) { WebtoonsIdApi.fetchCatalog(page = 1, query = primaryQuery) }.orEmpty() }
                )
            }
            tasks.awaitAll().flatten()
        }

        // Only query fallback/AniList alias sources if primary returned nothing
        if (rawAll.isEmpty()) {
            variants = withTimeoutOrNull(1000L) { SearchAliasHelper.resolveComicAliases(trimmed) } ?: variants
            val altQuery = variants.getOrNull(1)
            val extra = coroutineScope {
                val tasks = buildList {
                    if (altQuery != null) {
                        add(async { withTimeoutOrNull(1200L) { WurmzApi.searchComics(altQuery, typeFilter) }.orEmpty() })
                        add(async { withTimeoutOrNull(1200L) { KomikIndoApi.searchComics(altQuery, typeFilter) }.orEmpty() })
                    }
                    add(async { withTimeoutOrNull(1200L) { WeebCentralApi.searchComics(primaryQuery, typeFilter) }.orEmpty() })
                    add(async { withTimeoutOrNull(1200L) { MangaPillApi.searchComics(primaryQuery, typeFilter, page = 1) }.orEmpty() })
                }
                tasks.awaitAll().flatten()
            }
            rawAll = rawAll + extra
        }

        val seenIds = HashSet<String>()
        val dedupedById = rawAll.filter { seenIds.add(it.id) }

        fun sourcePriority(id: String): Int = when {
            id.startsWith("ki_") -> 48 // KomikIndo ID (Indonesian, reliable active CDN)
            id.startsWith("wz_") -> 44 // Wurmz ID (Indonesian scanlations)
            id.startsWith("km_") -> 40 // Komiku ID (Indonesian)
            id.startsWith("wt_") -> 20 // Webtoon ID (lower priority if Daily Pass 7 ch)
            id.startsWith("wc_") -> 18 // WeebCentral (English full chapters)
            else -> 10                 // MangaPill fallback
        }

        val scored = dedupedById.mapNotNull { item ->
            val baseScore = SearchAliasHelper.scoreTitleMatch(item.title, variants)
            if (baseScore < 60) return@mapNotNull null
            val chapterWeight = item.estimatedChapters.coerceAtMost(300)
            val bonus = sourcePriority(item.id)
            item to (baseScore + chapterWeight * 2 + bonus)
        }

        if (scored.isEmpty()) return@withContext emptyList()

        val sorted = scored
            .sortedWith(
                compareByDescending<Pair<ComicItem, Int>> { it.second }
                    .thenByDescending { it.first.estimatedChapters }
            )

        // Deduplicate twin/alias titles -> keep only the single entry with most chapters & best match
        val seenCanonical = HashSet<String>()
        val uniqueBest = ArrayList<ComicItem>()
        for ((item, _) in sorted) {
            val key = SearchAliasHelper.canonicalKey(item.title)
            if (key.isNotBlank() && seenCanonical.add(key)) {
                uniqueBest.add(item)
            }
        }

        val isUminekoQuery = trimmed.contains("umineko", ignoreCase = true)
        val sortedResult = if (isUminekoQuery) {
            uniqueBest
                .sortedWith(
                    compareBy<ComicItem> {
                        Regex("""episode\s*(\d+)""", RegexOption.IGNORE_CASE)
                            .find(it.title)?.groupValues?.get(1)?.toIntOrNull() ?: 99
                    }.thenBy { it.title }
                )
                .take(12)
        } else {
            uniqueBest.take(5)
        }
        withContext(Dispatchers.Main) {
            registerComics(sortedResult)
        }
        return@withContext sortedResult
    }

    suspend fun loadCatalog(
        typeFilter: ComicType?,
        query: String,
        genre: String = "Semua",
        status: String = "Semua",
        reset: Boolean = true
    ) {
        val key = "${typeFilter?.name ?: "ALL"}|${query.trim()}|$genre|$status"
        if (reset) {
            if (key == lastQueryKey && comics.isNotEmpty()) return
            lastQueryKey = key
            currentPage = 0
            comics = emptyList()
            hasMoreCatalog = true
        } else {
            if (isLoadingMore || !hasMoreCatalog) return
        }

        val myReq = ++activeReqId
        if (reset) isLoadingCatalog = true else isLoadingMore = true
        try {
            if (query.isNotBlank()) {
                if (!reset) {
                    hasMoreCatalog = false
                    return
                }
                val ranked = searchComicsRanked(query, typeFilter)
                if (myReq != activeReqId) return
                comics = ranked
                hasMoreCatalog = false
                return
            }

            if (genre != "Semua" || status != "Semua") {
                val nextPage = if (reset) 1 else currentPage + 1
                val fetched = KomikIndoApi.fetchCatalog(
                    typeFilter = typeFilter,
                    page = nextPage,
                    genre = genre,
                    status = status
                )
                if (myReq != activeReqId) return
                if (fetched.isNotEmpty()) {
                    currentPage = nextPage
                    val seen = comics.map { it.id }.toHashSet()
                    val uniqueNew = fetched.filter { seen.add(it.id) }
                    registerComics(uniqueNew)
                    comics = comics + uniqueNew
                    hasMoreCatalog = true
                } else {
                    hasMoreCatalog = false
                }
                return
            }

            val pagesToFetch = if (reset) {
                (1..4).toList() // Load 40 comics immediately
            } else {
                listOf(currentPage + 1, currentPage + 2, currentPage + 3) // +30 comics per batch
            }

            val fetched = if (typeFilter == ComicType.WEBTOON) {
                val wtPage = if (reset) 1 else (currentPage / 4) + 1
                val (wtList, kmList, kiList) = coroutineScope {
                    val wt = async { WebtoonsIdApi.fetchCatalog(page = wtPage, query = "") }
                    val km = pagesToFetch.map { p ->
                        async { KeiyoushiComicApi.fetchCatalog(typeFilter, page = p, query = "") }
                    }
                    val ki = async { KomikIndoApi.fetchCatalog(typeFilter, page = wtPage) }
                    Triple(wt.await(), km.awaitAll().flatten(), ki.await())
                }
                if (myReq != activeReqId) return
                wtList + kmList + kiList
            } else if (typeFilter == null && reset) {
                val (wtList, kmList, kiList) = coroutineScope {
                    val wt = async { WebtoonsIdApi.fetchCatalog(page = 1, query = "") }
                    val km = pagesToFetch.map { p ->
                        async { KeiyoushiComicApi.fetchCatalog(null, page = p, query = "") }
                    }
                    val ki = async { KomikIndoApi.fetchCatalog(null, page = 1) }
                    Triple(wt.await(), km.awaitAll().flatten(), ki.await())
                }
                if (myReq != activeReqId) return
                kiList + kmList + wtList
            } else {
                val (kiList, kmList) = coroutineScope {
                    val ki = async { KomikIndoApi.fetchCatalog(typeFilter, page = (currentPage / 4) + 1) }
                    val km = pagesToFetch.map { p ->
                        async { KeiyoushiComicApi.fetchCatalog(typeFilter, page = p, query = "") }
                    }
                    ki.await() to km.awaitAll().flatten()
                }
                if (myReq != activeReqId) return
                kiList + kmList
            }

            if (fetched.isNotEmpty()) {
                currentPage = pagesToFetch.last()
                val seen = comics.map { it.id }.toHashSet()
                val uniqueNew = fetched.filter { seen.add(it.id) }
                registerComics(uniqueNew)
                comics = comics + uniqueNew
                hasMoreCatalog = true
            } else {
                hasMoreCatalog = false
            }
        } finally {
            if (myReq == activeReqId) {
                isLoadingCatalog = false
                isLoadingMore = false
            }
        }
    }

    private fun chapterNum(title: String): Double? =
        Regex("""(\d+(?:\.\d+)?)""").find(title)?.groupValues?.get(1)?.toDoubleOrNull()

    /** Sort numerically and drop stray outlier chapters (e.g. 96 -> 461 jumps) in O(N log N). */
    fun sanitizeChapters(list: List<ComicChapter>): List<ComicChapter> {
        if (list.size < 3) return list
        val keyed = list.map { ch -> ch to chapterNum(ch.title) }
            .sortedBy { it.second ?: Double.MAX_VALUE }
        val kept = ArrayList<ComicChapter>(keyed.size)
        var prev: Double? = null
        for ((ch, n) in keyed) {
            if (n != null && prev != null && n - prev > 30) break
            kept.add(ch)
            if (n != null) prev = n
        }
        return kept.mapIndexed { idx, ch -> ch.copy(number = idx + 1) }
    }

    suspend fun loadDetailIfNeeded(comicId: String): ComicItem? {
        val current = getComicById(comicId) ?: return null
        if (current.chapters.isNotEmpty()) return current
        if (loadingDetails[comicId] == true) return current

        loadingDetails[comicId] = true
        return try {
            var loaded = KeiyoushiComicApi.fetchComicDetail(current).let { c ->
                c.copy(chapters = sanitizeChapters(c.chapters))
            }

            // If chapters are empty OR Umineko non-MangaPill (incomplete KomikIndo), fallback to MangaPill
            if ((loaded.chapters.isEmpty() || (loaded.title.contains("Umineko", ignoreCase = true) && !loaded.id.startsWith("mp_"))) && !loaded.id.startsWith("mp_")) {
                val mpMatches = MangaPillApi.searchComics(loaded.title, loaded.type, page = 1)
                val bestMp = mpMatches.firstOrNull { m ->
                    SearchAliasHelper.canonicalKey(m.title) == SearchAliasHelper.canonicalKey(loaded.title)
                } ?: mpMatches.firstOrNull()
                if (bestMp != null) {
                    val mpLoaded = MangaPillApi.fetchComicDetail(bestMp).let { c ->
                        c.copy(chapters = sanitizeChapters(c.chapters))
                    }
                    if (mpLoaded.chapters.size > loaded.chapters.size) {
                        loaded = loaded.copy(
                            synopsis = loaded.synopsis.ifBlank { mpLoaded.synopsis },
                            genres = if (mpLoaded.genres.size > loaded.genres.size) mpLoaded.genres else loaded.genres,
                            chapters = mpLoaded.chapters
                        )
                    }
                }
            }

            // Only check Wurmz fallback when chapters look incomplete (< 40) or from Webtoon Daily Pass
            if (!loaded.id.startsWith("wz_") && (loaded.id.startsWith("wt_") || loaded.chapters.size < 40)) {
                val aliases = SearchAliasHelper.getCuratedAliases(loaded.title).take(2)
                val wurmzMatches = aliases.flatMap { q ->
                    WurmzApi.searchComics(q, typeFilter = null)
                }
                val loadedKey = SearchAliasHelper.canonicalKey(loaded.title)
                val bestWurmz = wurmzMatches.firstOrNull { w ->
                    SearchAliasHelper.canonicalKey(w.title) == loadedKey ||
                        SearchAliasHelper.scoreTitleMatch(w.title, aliases) >= 820
                }
                if (bestWurmz != null && (bestWurmz.estimatedChapters > loaded.chapters.size || loaded.chapters.size <= 15)) {
                    val wurmzLoaded = WurmzApi.fetchComicDetail(bestWurmz).let { c ->
                        c.copy(chapters = sanitizeChapters(c.chapters))
                    }
                    if (wurmzLoaded.chapters.size > loaded.chapters.size) {
                        loaded = loaded.copy(
                            synopsis = loaded.synopsis.ifBlank { wurmzLoaded.synopsis },
                            genres = if (wurmzLoaded.genres.size > loaded.genres.size) wurmzLoaded.genres else loaded.genres,
                            chapters = wurmzLoaded.chapters
                        )
                    }
                }
            }

            comicLookup[comicId] = loaded
            comics = comics.map { if (it.id == comicId) loaded else it }
            if (loaded.chapters.isNotEmpty() && comicBookshelves[comicId] == BookshelfType.READ) {
                val isOngoing = !loaded.status.equals("Tamat", ignoreCase = true) &&
                    !loaded.status.equals("Completed", ignoreCase = true) &&
                    !loaded.status.equals("Finished", ignoreCase = true)
                if (isOngoing) {
                    val prevProg = GuestStorage.loadAllComicProgress().find { it.comicId == comicId }
                    val newTotal = loaded.chapters.size
                    if (prevProg != null && (newTotal > prevProg.totalChapters || prevProg.currentChapter < newTotal)) {
                        updateComicBookshelf(loaded, BookshelfType.CURRENTLY_READING)
                        GuestStorage.saveComicProgressEntry(
                            prevProg.copy(totalChapters = newTotal, updatedAt = System.currentTimeMillis())
                        )
                        SupabaseSync.pushReadingProgress("comic", comicId, prevProg.currentChapter, newTotal)
                    }
                }
            }
            loaded
        } finally {
            loadingDetails[comicId] = false
        }
    }
}
