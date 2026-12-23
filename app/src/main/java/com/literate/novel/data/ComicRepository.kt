package com.literate.novel.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.literate.novel.core.AppLog

object ComicRepository {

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
    private var lastCatalogAtMs = 0L
    private var activeReqId = 0
    // Bumped on every catalog reset / account clear. Adult-source
    // results merge asynchronously after the fast sources publish;
    // the generation tells a still-current merge from one belonging
    // to a superseded catalog (load-more does not bump it).
    private var catalogGeneration = 0
    private val detailLoadedAtMs = mutableMapOf<String, Long>()

    // Reset, pull-to-refresh, and load-more serialize here: without
    // it a refresh and a debounced reset (or a load-more queued
    // behind a filter change) interleave their page/list mutations
    // and append pages from two different keys.
    private val catalogMutex = Mutex()

    private val loadingDetails = mutableStateMapOf<String, Boolean>()
    private val comicLookup = mutableMapOf<String, ComicItem>()
    private val repoScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    var comicBookshelves by mutableStateOf(GuestStorage.loadComicBookshelves())
        private set

    init {
        for (c in GuestStorage.loadBookmarkedComicMetas()) {
            comicLookup.putIfAbsent(c.id, c)
        }
        // Initial shelf snapshot may predate Room hydration (JSON
        // fallback); re-read once Room state lands.
        GuestStorage.addRoomHydrationListener {
            val shelves = GuestStorage.loadComicBookshelves()
            if (shelves != comicBookshelves) comicBookshelves = shelves
        }
    }

    fun removeComicProgress(comicId: String) {
        GuestStorage.removeComicProgressEntry(comicId)
        SupabaseSync.deleteReadingProgress("comic", comicId)
    }

    fun getComicBookshelf(comicId: String): BookshelfType? = comicBookshelves[comicId]

    fun updateComicBookshelf(comic: ComicItem, shelf: BookshelfType?) {
        comicLookup[comic.id] = comic
        val next = comicBookshelves.toMutableMap()
        if (shelf == null) {
            next.remove(comic.id)
            GuestStorage.removeComicProgressEntry(comic.id)
            SupabaseSync.deleteReadingProgress("comic", comic.id)
        } else {
            next[comic.id] = shelf
            GuestStorage.saveBookmarkedComicMeta(comic)
        }
        comicBookshelves = next
        GuestStorage.saveComicBookshelves(next, durable = shelf == null)
        SupabaseSync.pushCollectionItem("comic", comic.id, comic.title, comic.coverUrl, shelf)
    }

    fun updateComicReadingProgress(
        comic: ComicItem,
        currentChapter: Int,
        totalChapters: Int,
        isChapterFinished: Boolean
    ) {
        // currentChapter is the provider identity (e.g. 50); progress
        // percent/completion/cloud use its position (e.g. 1 of 3).
        val (position, safeTotal) = comicProgressPosition(
            comic.chapters, currentChapter, totalChapters
        )
        val updatedAtMs = System.currentTimeMillis()
        GuestStorage.saveComicProgressEntry(
            GuestStorage.ComicProgressEntry(
                comicId = comic.id,
                title = comic.title,
                coverUrl = comic.coverUrl,
                currentChapter = currentChapter,
                currentPosition = position,
                totalChapters = safeTotal,
                path = comic.path,
                updatedAt = updatedAtMs
            )
        )
        SupabaseSync.pushReadingProgress(
            "comic", comic.id, position, safeTotal,
            clientUpdatedAtMs = updatedAtMs
        )

        val currentShelf = getComicBookshelf(comic.id)
        if (currentShelf != null) {
            val isLastChapter = position >= safeTotal
            val newShelf = when {
                isLastChapter && isChapterFinished -> BookshelfType.READ
                currentShelf == BookshelfType.READ && isLastChapter -> BookshelfType.READ
                else -> BookshelfType.CURRENTLY_READING
            }
            if (currentShelf != newShelf) {
                updateComicBookshelf(comic, newShelf)
            }
        }
    }

    fun getBookmarkedComics(shelf: BookshelfType): List<ComicItem> {
        val ids = comicBookshelves.filterValues { it == shelf }.keys
            .filter { AgeGate.isAdult() || !AgeGate.isAdultItem(it) }
        return ids.mapNotNull { getComicById(it) }
    }

    fun clearLocalCollections() {
        comicBookshelves = emptyMap()
        comicLookup.clear()
        // Account change: adult items and their loaded chapters must not
        // survive into the guest/next account, and the catalog must not
        // early-return as fresh with the previous account's list.
        comics = comics.filterNot { AgeGate.isAdultItem(it.id) }
            .map { it.copy(chapters = emptyList()) }
        lastCatalogAtMs = 0L
        lastQueryKey = ""
        catalogGeneration++
        detailLoadedAtMs.clear()
        // Invalidate any in-flight load and clear its loading flags:
        // the invalidated request skips the flag reset in its
        // finally, and sign-out starts no replacement load.
        activeReqId++
        isLoadingCatalog = false
        isLoadingMore = false
        GuestStorage.saveComicBookshelves(emptyMap())
    }

    fun applyCloudCollections(items: List<ComicItem>, shelves: Map<String, BookshelfType>) {
        val visibleItems = if (AgeGate.isAdult()) items
            else items.filterNot { AgeGate.isAdultItem(it.id) }
        val visibleShelves = if (AgeGate.isAdult()) shelves
            else shelves.filterKeys { !AgeGate.isAdultItem(it) }
        val shelfMetas = ArrayList<ComicItem>()
        for (raw in visibleItems) {
            val c = raw.copy(title = cleanComicTitle(raw.title).ifBlank { raw.title })
            comicLookup[c.id] = c
            if (visibleShelves.containsKey(c.id)) {
                shelfMetas.add(c)
            }
        }
        // One bulk JSON rebuild for the import, not one per comic.
        GuestStorage.saveBookmarkedComicMetas(shelfMetas)
        comicBookshelves = visibleShelves
        GuestStorage.saveComicBookshelves(visibleShelves)
    }

    fun cleanComicTitle(raw: String): String = raw
        .replace(Regex("""^(?:Baca\s+(?:Komik|Manga|Manhwa|Manhua)\s+)""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\s*(?:Bahasa\s+Indonesia|Sub\s+Indo|Indonesia)\s*$""", RegexOption.IGNORE_CASE), "")
        .trim()

    private fun isUuidLike(text: String): Boolean {
        val clean = text.removePrefix("sg_").removePrefix("md_").trim()
        return Regex("""^[0-9a-fA-F]{8}[-\s][0-9a-fA-F]{4}[-\s][0-9a-fA-F]{4}[-\s][0-9a-fA-F]{4}[-\s][0-9a-fA-F]{12}$""")
            .matches(clean)
    }

    private fun readableTitleFromId(id: String): String {
        val slug = id
            .removePrefix("wz_manga_")
            .removePrefix("wz_manhwa_")
            .removePrefix("wz_")
            .removePrefix("ki_")
            .removePrefix("km_")
            .removePrefix("sg_")
            .removePrefix("md_")
            .removePrefix("wt_")
        if (isUuidLike(slug)) return ""
        return cleanComicTitle(
            slug.replace('-', ' ').replace('_', ' ').trim()
                .split(Regex("\\s+"))
                .filter { it.isNotBlank() }
                .joinToString(" ") { w -> w.replaceFirstChar { c -> c.uppercase() } }
        ).ifBlank { id }
    }

    private val resolvingMetaIds = java.util.Collections.synchronizedSet(HashSet<String>())

    fun applyCloudReadingProgress(rawEntries: List<GuestStorage.ComicProgressEntry>) {
        val entries = if (AgeGate.isAdult()) rawEntries
            else rawEntries.filterNot { AgeGate.isAdultItem(it.comicId) }
        val existingById = GuestStorage.loadAllComicProgress().associateBy { it.comicId }
        // Per-item merge, never wholesale replace (21 Dec 2026
        // review): a cloud row applies only when it is at least as
        // new as the local entry and no local write/delete for the
        // item is still in flight. Local-only progress (guest
        // reading, adult items filtered out above while locked,
        // a push that has not landed) survives the pull.
        val pendingPushIds = SupabaseSync.pendingProgressPushIds("comic")
        val pendingDeleteIds = SupabaseSync.pendingProgressDeleteIds("comic")
        val cloudWinners = entries.filter { entry ->
            entry.comicId !in pendingDeleteIds && cloudProgressWins(
                existingById[entry.comicId]?.updatedAt ?: 0L,
                entry.updatedAt,
                entry.comicId in pendingPushIds
            )
        }
        val toResolve = ArrayList<String>()
        val normalized = cloudWinners.map { entry ->
            val prev = existingById[entry.comicId]
            val mem = getComicById(entry.comicId)
            val rawTitle = when {
                entry.title.isNotBlank() && entry.title != entry.comicId && !isUuidLike(entry.title) -> entry.title
                mem != null && mem.title.isNotBlank() && mem.title != mem.id && !isUuidLike(mem.title) -> mem.title
                prev != null && prev.title.isNotBlank() && prev.title != prev.comicId && !isUuidLike(prev.title) -> prev.title
                else -> readableTitleFromId(entry.comicId)
            }
            val cleanTitle = cleanComicTitle(rawTitle).ifBlank { "Memuat komik..." }
            val cover = entry.coverUrl
                .ifBlank { mem?.coverUrl.orEmpty() }
                .ifBlank { prev?.coverUrl.orEmpty() }
            val path = entry.path
                .ifBlank { mem?.path.orEmpty() }
                .ifBlank { prev?.path.orEmpty() }

            if ((rawTitle.isBlank() || cover.isBlank()) && entry.comicId.startsWith("sg_")) {
                toResolve.add(entry.comicId)
            }

            // Cloud rows carry position, not provider identity. Keep
            // the local identity when it still matches that position;
            // otherwise resolve it from loaded chapters if possible.
            // Unresolved stays separate (identity 0 + flag): storing
            // the position as currentChapter made resume treat it as
            // an identity (position 3 of [3, 7, 9] opened chapter 3).
            val cloudPosition = entry.effectivePosition
            val (identity, resolved) = cloudProgressIdentity(
                prev, mem?.chapters.orEmpty(), cloudPosition
            )
            val fixed = entry.copy(
                title = cleanTitle,
                coverUrl = cover,
                path = path,
                currentChapter = identity,
                currentPosition = cloudPosition,
                identityResolved = resolved
            )
            ensureComicRegistered(fixed)
            fixed
        }
        val appliedIds = normalized.map { it.comicId }.toSet()
        val keptLocal = existingById.values.filter {
            it.comicId !in appliedIds && it.comicId !in pendingDeleteIds
        }
        val merged = (normalized + keptLocal)
            .sortedByDescending { it.updatedAt }
        GuestStorage.replaceAllComicProgress(merged)
        // Local entry beat a cloud row on stamp but its push is not
        // in flight (it failed, or predates login): re-push it so
        // cloud converges instead of re-litigating every pull.
        for (entry in entries) {
            val local = existingById[entry.comicId] ?: continue
            if (entry.comicId in appliedIds ||
                entry.comicId in pendingPushIds ||
                entry.comicId in pendingDeleteIds ||
                local.updatedAt <= entry.updatedAt
            ) continue
            SupabaseSync.pushReadingProgress(
                "comic", local.comicId, local.effectivePosition,
                local.totalChapters, clientUpdatedAtMs = local.updatedAt,
                isConvergenceRepush = true
            )
        }

        for (cid in toResolve.distinct()) {
            if (!resolvingMetaIds.add(cid)) continue
            repoScope.launch {
                try {
                    val meta = ShinigamiApi.fetchMetaById(cid) ?: return@launch
                    val (realTitle, realCover) = meta
                    val cleaned = cleanComicTitle(realTitle).ifBlank { realTitle }
                    val curList = GuestStorage.loadAllComicProgress()
                    val target = curList.find { it.comicId == cid } ?: return@launch
                    val updated = target.copy(
                        title = cleaned,
                        coverUrl = realCover.ifBlank { target.coverUrl }
                    )
                    GuestStorage.saveComicProgressEntry(updated)
                    comicLookup[cid]?.let { old ->
                        comicLookup[cid] = old.copy(
                            title = cleaned,
                            coverUrl = realCover.ifBlank { old.coverUrl }
                        )
                    }
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        SupabaseSync.notifyCollectionChanged()
                    }
                } finally {
                    resolvingMetaIds.remove(cid)
                }
            }
        }
    }

    fun isLoadingDetail(comicId: String): Boolean = loadingDetails[comicId] == true

    private val detailErrors = mutableStateMapOf<String, String>()
    fun detailError(comicId: String): String? = detailErrors[comicId]

    fun getComicById(id: String): ComicItem? {
        if (AgeGate.isAdultItem(id) && !AgeGate.isAdult()) return null
        return comics.find { it.id == id } ?: comicLookup[id]
    }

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
                    async { withTimeoutOrNull(2500L) { ShinigamiApi.searchComics("Umineko", typeFilter, page = 1) }.orEmpty() },
                    async { withTimeoutOrNull(2500L) { KomikIndoApi.searchComics("Umineko", typeFilter) }.orEmpty() },
                    async { withTimeoutOrNull(2500L) { BacaKomikApi.searchComics("Umineko", typeFilter) }.orEmpty() },
                    async { withTimeoutOrNull(2000L) { WurmzApi.searchComics("Umineko", typeFilter) }.orEmpty() },
                    async { withTimeoutOrNull(2000L) { MangaDexApi.searchComics("Umineko", typeFilter, page = 1) }.orEmpty() }
                )
                typeFilter == ComicType.WEBTOON -> listOf(
                    async { withTimeoutOrNull(1800L) { ShinigamiApi.searchComics(primaryQuery, typeFilter, page = 1) }.orEmpty() },
                    async { withTimeoutOrNull(1400L) { WurmzApi.searchComics(primaryQuery, typeFilter) }.orEmpty() },
                    async { withTimeoutOrNull(1400L) { WebtoonsIdApi.fetchCatalog(page = 1, query = primaryQuery) }.orEmpty() },
                    async { withTimeoutOrNull(1800L) { KiryuuApi.searchComics(primaryQuery, typeFilter) }.orEmpty() }
                )
                typeFilter == ComicType.MANHWA -> listOf(
                    async { withTimeoutOrNull(1800L) { ShinigamiApi.searchComics(primaryQuery, typeFilter, page = 1) }.orEmpty() },
                    async { withTimeoutOrNull(1400L) { WurmzApi.searchComics(primaryQuery, typeFilter) }.orEmpty() },
                    async { withTimeoutOrNull(1400L) { KomikIndoApi.searchComics(primaryQuery, typeFilter) }.orEmpty() },
                    async { withTimeoutOrNull(1800L) { KiryuuApi.searchComics(primaryQuery, typeFilter) }.orEmpty() },
                    async { withTimeoutOrNull(1800L) { IkiruApi.searchComics(primaryQuery, typeFilter) }.orEmpty() },
                    async { withTimeoutOrNull(1600L) { MangaDexApi.searchComics(primaryQuery, typeFilter, page = 1) }.orEmpty() }
                )
                typeFilter == ComicType.MANGA -> listOf(
                    async { withTimeoutOrNull(1800L) { ShinigamiApi.searchComics(primaryQuery, typeFilter, page = 1) }.orEmpty() },
                    async { withTimeoutOrNull(1400L) { KomikIndoApi.searchComics(primaryQuery, typeFilter) }.orEmpty() },
                    async { withTimeoutOrNull(1400L) { BacaKomikApi.searchComics(primaryQuery, typeFilter) }.orEmpty() },
                    async { withTimeoutOrNull(1800L) { KiryuuApi.searchComics(primaryQuery, typeFilter) }.orEmpty() },
                    async { withTimeoutOrNull(1800L) { MangaDexApi.searchComics(primaryQuery, typeFilter, page = 1) }.orEmpty() },
                    async { (if (AgeGate.isAdult()) withTimeoutOrNull(8000L) { MangaSusukuApi.searchComics(primaryQuery) } else emptyList()).orEmpty() },
                    async { (if (AgeGate.isAdult()) withTimeoutOrNull(6000L) { NHentaiApi.searchComics(primaryQuery) } else emptyList()).orEmpty() }
                )
                else -> listOf(
                    async { withTimeoutOrNull(1800L) { ShinigamiApi.searchComics(primaryQuery, null, page = 1) }.orEmpty() },
                    async { withTimeoutOrNull(1800L) { WurmzApi.searchComics(primaryQuery, null) }.orEmpty() },
                    async { withTimeoutOrNull(1800L) { KomikIndoApi.searchComics(primaryQuery, null) }.orEmpty() },
                    async { withTimeoutOrNull(1800L) { WebtoonsIdApi.fetchCatalog(page = 1, query = primaryQuery) }.orEmpty() },
                    async { withTimeoutOrNull(1800L) { BacaKomikApi.searchComics(primaryQuery, null) }.orEmpty() },
                    async { withTimeoutOrNull(1800L) { KiryuuApi.searchComics(primaryQuery, null) }.orEmpty() },
                    async { withTimeoutOrNull(1800L) { IkiruApi.searchComics(primaryQuery, null) }.orEmpty() },
                    async { withTimeoutOrNull(1800L) { MangaDexApi.searchComics(primaryQuery, null, page = 1) }.orEmpty() },
                    async { (if (AgeGate.isAdult()) withTimeoutOrNull(8000L) { MangaSusukuApi.searchComics(primaryQuery) } else emptyList()).orEmpty() },
                    async { (if (AgeGate.isAdult()) withTimeoutOrNull(6000L) { NHentaiApi.searchComics(primaryQuery) } else emptyList()).orEmpty() }
                )
            }
            tasks.awaitAll().flatten()
        }

        if (rawAll.isEmpty()) {
            variants = withTimeoutOrNull(1000L) { SearchAliasHelper.resolveComicAliases(trimmed) } ?: variants
            val altQuery = variants.getOrNull(1)
            val extra = coroutineScope {
                val tasks = buildList {
                    if (altQuery != null) {
                        add(async { withTimeoutOrNull(1200L) { WurmzApi.searchComics(altQuery, typeFilter) }.orEmpty() })
                        add(async { withTimeoutOrNull(1200L) { KomikIndoApi.searchComics(altQuery, typeFilter) }.orEmpty() })
                        add(async { withTimeoutOrNull(1200L) { BacaKomikApi.searchComics(altQuery, typeFilter) }.orEmpty() })
                    }
                }
                tasks.awaitAll().flatten()
            }
            rawAll = rawAll + extra
        }

        val seenIds = HashSet<String>()
        val dedupedById = rawAll.filter { seenIds.add(it.id) }

        fun sourcePriority(id: String): Int =
            com.literate.novel.data.source.ComicSourceRegistry.priorityFor(id)

        val scored = dedupedById.mapNotNull { item ->
            val baseScore = SearchAliasHelper.scoreTitleMatch(item.title, variants)
            if (baseScore < 60) return@mapNotNull null
            val chapterWeight = item.estimatedChapters.coerceAtMost(2000)
            val bonus = sourcePriority(item.id)
            item to (baseScore + chapterWeight * 2 + bonus)
        }

        if (scored.isEmpty()) return@withContext emptyList()

        val grouped = LinkedHashMap<String, MutableList<Pair<ComicItem, Int>>>()
        for (pair in scored) {
            val key = SearchAliasHelper.canonicalGroupKey(pair.first.title)
            if (key.isNotBlank()) {
                grouped.getOrPut(key) { ArrayList() }.add(pair)
            }
        }

        val uniqueBest = grouped.values.map { group ->
            val bestScore = group.maxOf { it.second }
            val bestItem = group.maxWith(
                compareBy<Pair<ComicItem, Int>> { it.first.estimatedChapters }
                    .thenBy { sourcePriority(it.first.id) }
                    .thenBy { it.second }
            ).first
            bestItem to bestScore
        }.sortedWith(
            compareByDescending<Pair<ComicItem, Int>> { it.second }
                .thenByDescending { it.first.estimatedChapters }
        ).map { it.first }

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

    internal data class CatalogPageMerge(
        val items: List<ComicItem>,
        val hasMore: Boolean
    )

    /**
     * Merge one fetched page. Pagination stops when a page adds
     * nothing new — empty, or entirely duplicates of what is already
     * shown (a source ignoring its page parameter returns page 1
     * forever). The old code set hasMore=true for any non-empty
     * fetch, so duplicate pages paginated without end.
     */
    internal fun mergeCatalogPage(
        existing: List<ComicItem>,
        fetched: List<ComicItem>,
        reset: Boolean
    ): CatalogPageMerge {
        val seen = if (reset) HashSet() else existing.map { it.id }.toHashSet()
        val uniqueNew = fetched.filter { seen.add(it.id) }
        return CatalogPageMerge(
            items = if (reset) uniqueNew else existing + uniqueNew,
            hasMore = uniqueNew.isNotEmpty()
        )
    }

    /**
     * Page for the single-page providers, derived from the
     * BacaKomik page counter (reset fetches 1..4, each append adds
     * 3): appends at currentPage 4/7/10 map to provider pages
     * 2/3/4. The old Webtoon formula (currentPage/4+1) repeated
     * page 2 on consecutive appends, which the duplicate-page stop
     * would read as the end of the catalog.
     */
    internal fun catalogSubPage(currentPage: Int): Int =
        maxOf(1, (currentPage + 2) / 3)

    /** TTL reuse decision: only a stamped success may be reused. */
    internal fun shouldReuseCatalog(
        key: String,
        lastKey: String,
        hasItems: Boolean,
        lastSuccessAtMs: Long,
        nowMs: Long
    ): Boolean = key == lastKey && hasItems &&
        nowMs - lastSuccessAtMs <= 30 * 60 * 1000L

    /**
     * Catalog identity includes the age-gate state: unlocking used
     * to leave the locked catalog "fresh" for the rest of its
     * 30-minute TTL, so adult sources never appeared until a manual
     * refresh. A different key also keeps the adult catalog cache
     * separate from the locked one.
     */
    internal fun catalogKey(
        typeFilter: ComicType?,
        query: String,
        genre: String,
        status: String,
        adultUnlocked: Boolean
    ): String = "${typeFilter?.name ?: "ALL"}|${query.trim()}|$genre|$status" +
        "|adult=$adultUnlocked"

    /** Adult merge applies only to the catalog generation that asked. */
    internal fun shouldApplyAdultCatalog(
        capturedGeneration: Int,
        currentGeneration: Int,
        capturedKey: String,
        currentKey: String,
        adultUnlocked: Boolean
    ): Boolean = adultUnlocked &&
        capturedGeneration == currentGeneration && capturedKey == currentKey

    /** Detail chapters refresh after this long instead of never. */
    internal const val DETAIL_TTL_MS = 6L * 60 * 60 * 1000

    internal fun shouldRefreshDetail(
        hasChapters: Boolean,
        loadedAtMs: Long,
        nowMs: Long
    ): Boolean = !hasChapters || loadedAtMs <= 0L ||
        nowMs - loadedAtMs >= DETAIL_TTL_MS

    suspend fun loadCatalog(
        typeFilter: ComicType?,
        query: String,
        genre: String = "Semua",
        status: String = "Semua",
        reset: Boolean = true,
        forceRefresh: Boolean = false
    ) = catalogMutex.withLock {
        loadCatalogLocked(typeFilter, query, genre, status, reset, forceRefresh)
    }

    private suspend fun loadCatalogLocked(
        typeFilter: ComicType?,
        query: String,
        genre: String = "Semua",
        status: String = "Semua",
        reset: Boolean = true,
        forceRefresh: Boolean = false
    ) {
        val key = catalogKey(typeFilter, query, genre, status, AgeGate.isAdult())
        if (reset) {
            if (!forceRefresh && shouldReuseCatalog(
                    key, lastQueryKey, comics.isNotEmpty(),
                    lastCatalogAtMs, System.currentTimeMillis()
                )
            ) return
            // No TTL stamp here: stamping before the fetch made a
            // failed/cancelled reset look fresh for 30 minutes, with
            // cached rows stranded as if current. The stamp lands
            // only when a fetch actually succeeds (markCatalogSuccess).
            lastQueryKey = key
            catalogGeneration++
            currentPage = 0
            comics = emptyList()
            hasMoreCatalog = true
        } else {
            // A load-more queued behind a filter change belongs to
            // the old key; appending it would mix two catalogs.
            if (key != lastQueryKey || isLoadingMore || !hasMoreCatalog) return
        }

        val myReq = ++activeReqId
        if (reset) isLoadingCatalog = true else isLoadingMore = true
        val cacheable = reset && query.isBlank() && genre == "Semua" && status == "Semua"
        var succeeded = false
        fun markCatalogSuccess() {
            succeeded = true
            if (reset) lastCatalogAtMs = System.currentTimeMillis()
        }
        try {
            if (cacheable) {
                val cached = CatalogCache.load(key)
                if (myReq == activeReqId && cached.isNotEmpty()) {
                    registerComics(cached)
                    comics = cached
                }
            }
            if (query.isNotBlank()) {
                if (!reset) {
                    hasMoreCatalog = false
                    return
                }
                val ranked = searchComicsRanked(query, typeFilter)
                if (myReq != activeReqId) return
                comics = ranked
                hasMoreCatalog = false
                markCatalogSuccess()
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
                    val merge = mergeCatalogPage(comics, fetched, reset)
                    registerComics(merge.items)
                    comics = merge.items
                    hasMoreCatalog = merge.hasMore
                    if (merge.hasMore) currentPage = nextPage
                    markCatalogSuccess()
                } else {
                    hasMoreCatalog = false
                }
                return
            }

            val pagesToFetch = if (reset) {
                (1..4).toList()
            } else {
                listOf(currentPage + 1, currentPage + 2, currentPage + 3)
            }

            // Adult sources run beside the fast ones and merge in
            // when they land: awaiting MangaSusuku (15s cap) and
            // nhentai (6s) before publishing anything kept the whole
            // catalog spinner up for the slowest source.
            var adultDeferred: kotlinx.coroutines.Deferred<List<ComicItem>>? = null
            val fetched = if (typeFilter == ComicType.WEBTOON) {
                val wtPage = if (reset) 1 else catalogSubPage(currentPage)
                val results = coroutineScope {
                    val sg = async { withTimeoutOrNull(2200L) { ShinigamiApi.fetchCatalog(typeFilter, page = wtPage) }.orEmpty() }
                    val wt = async { WebtoonsIdApi.fetchCatalog(page = wtPage, query = "") }
                    val km = pagesToFetch.map { p ->
                        async { BacaKomikApi.fetchCatalog(typeFilter, page = p) }
                    }
                    val ki = async { KomikIndoApi.fetchCatalog(typeFilter, page = wtPage) }
                    val ky = async { withTimeoutOrNull(2500L) { KiryuuApi.fetchCatalog(typeFilter, page = wtPage) }.orEmpty() }
                    val ik = async { withTimeoutOrNull(2500L) { IkiruApi.fetchCatalog(typeFilter, page = wtPage) }.orEmpty() }
                    listOf(sg.await(), wt.await(), km.awaitAll().flatten(), ki.await(), ky.await(), ik.await())
                }
                if (myReq != activeReqId) return
                results[0] + results[1] + results[2] + results[3] + results[4] + results[5]
            } else if (typeFilter == null && reset) {
                if (AgeGate.isAdult()) {
                    adultDeferred = repoScope.async {
                        val ms = async {
                            withTimeoutOrNull(6000L) { MangaSusukuApi.fetchCatalog(page = 1) }.orEmpty()
                        }
                        val nh = async {
                            withTimeoutOrNull(4000L) { NHentaiApi.fetchCatalog(page = 1) }.orEmpty()
                        }
                        interleaveSources(listOf(ms.await(), nh.await()))
                    }
                }
                val results = coroutineScope {
                    val sg = async { withTimeoutOrNull(2200L) { ShinigamiApi.fetchCatalog(null, page = 1) }.orEmpty() }
                    val wt = async { WebtoonsIdApi.fetchCatalog(page = 1, query = "") }
                    val km = pagesToFetch.map { p ->
                        async { BacaKomikApi.fetchCatalog(null, page = p) }
                    }
                    val ki = async { KomikIndoApi.fetchCatalog(null, page = 1) }
                    val ky = async { withTimeoutOrNull(2500L) { KiryuuApi.fetchCatalog(null, page = 1) }.orEmpty() }
                    val ik = async { withTimeoutOrNull(2500L) { IkiruApi.fetchCatalog(null, page = 1) }.orEmpty() }
                    val md = async { withTimeoutOrNull(2200L) { MangaDexApi.searchComics("", ComicType.MANGA, page = 1) }.orEmpty() }
                    listOf(sg.await(), wt.await(), km.awaitAll().flatten(), ki.await(), md.await(), ky.await(), ik.await())
                }
                if (myReq != activeReqId) return
                interleaveSources(listOf(results[0], results[3], results[5], results[6], results[2], results[1], results[4]))
            } else {
                val subPage = catalogSubPage(currentPage)
                if ((typeFilter == ComicType.MANGA || typeFilter == null) &&
                    AgeGate.isAdult()
                ) {
                    adultDeferred = repoScope.async {
                        val ms = async {
                            withTimeoutOrNull(6000L) {
                                MangaSusukuApi.fetchCatalog(page = subPage)
                            }.orEmpty()
                        }
                        val nh = async {
                            withTimeoutOrNull(4000L) {
                                NHentaiApi.fetchCatalog(page = subPage)
                            }.orEmpty()
                        }
                        interleaveSources(listOf(ms.await(), nh.await()))
                    }
                }
                val results = coroutineScope {
                    val sg = async { withTimeoutOrNull(2200L) { ShinigamiApi.fetchCatalog(typeFilter, page = subPage) }.orEmpty() }
                    val ki = async { KomikIndoApi.fetchCatalog(typeFilter, page = subPage) }
                    val ky = async { withTimeoutOrNull(2500L) { KiryuuApi.fetchCatalog(typeFilter, page = subPage) }.orEmpty() }
                    val ik = async { withTimeoutOrNull(2500L) { IkiruApi.fetchCatalog(typeFilter, page = subPage) }.orEmpty() }
                    val km = pagesToFetch.map { p ->
                        async { BacaKomikApi.fetchCatalog(typeFilter, page = p) }
                    }
                    val md = async {
                        if (typeFilter == ComicType.MANGA || typeFilter == null) {
                            withTimeoutOrNull(2200L) { MangaDexApi.searchComics("", typeFilter, page = subPage) }.orEmpty()
                        } else emptyList()
                    }
                    listOf(sg.await(), ki.await(), ky.await(), ik.await(), km.awaitAll().flatten(), md.await())
                }
                if (myReq != activeReqId) return
                interleaveSources(results)
            }

            if (fetched.isNotEmpty()) {
                val merge = mergeCatalogPage(comics, fetched, reset)
                registerComics(merge.items)
                comics = merge.items
                if (merge.hasMore) currentPage = pagesToFetch.last()
                if (cacheable && reset) CatalogCache.store(key, merge.items)
                // CatalogCache.store suspends: a superseded reset must not
                // overwrite the active request's pagination decision.
                if (myReq == activeReqId) hasMoreCatalog = merge.hasMore
                markCatalogSuccess()
            } else {
                // Network empty: cached rows (if shown) stay as fallback,
                // but they are not a fresh catalog — the finally below
                // leaves the TTL unstamped so the next same-key reset
                // retries the network instead of early-returning.
                hasMoreCatalog = false
            }
            val adultJob = adultDeferred
            if (adultJob != null && myReq == activeReqId) {
                val capturedGeneration = catalogGeneration
                repoScope.launch {
                    val adultItems = try {
                        adultJob.await()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppLog.swallowed("ComicRepository", e)
                        emptyList()
                    }
                    if (adultItems.isEmpty()) return@launch
                    catalogMutex.withLock {
                        if (!shouldApplyAdultCatalog(
                                capturedGeneration, catalogGeneration,
                                key, lastQueryKey, AgeGate.isAdult()
                            )
                        ) return@withLock
                        val merge = mergeCatalogPage(comics, adultItems, reset = false)
                        if (merge.items.size == comics.size) return@withLock
                        registerComics(merge.items)
                        comics = merge.items
                        // New adult rows prove pagination is alive
                        // even when the fast page was empty or
                        // duplicate-only and stopped it (reset or
                        // load-more); advance past this page so the
                        // next append reaches later adult pages.
                        hasMoreCatalog = true
                        currentPage = maxOf(currentPage, pagesToFetch.last())
                        if (reset) {
                            lastCatalogAtMs = System.currentTimeMillis()
                            if (cacheable) CatalogCache.store(key, merge.items)
                        }
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // A provider throwing must not strand the TTL or crash the
            // caller; treat it as a failed fetch and stop pagination
            // until the next reset/refresh retries.
            if (myReq == activeReqId) hasMoreCatalog = false
        } finally {
            if (myReq == activeReqId) {
                isLoadingCatalog = false
                isLoadingMore = false
                // Failed, empty, or cancelled reset: never fresh.
                if (reset && !succeeded) lastCatalogAtMs = 0L
            }
        }
    }

    /** Round-robin merge so every source shows on the first screen. */
    private fun interleaveSources(lists: List<List<ComicItem>>): List<ComicItem> {
        val out = ArrayList<ComicItem>(lists.sumOf { it.size })
        var i = 0
        while (true) {
            var added = false
            for (list in lists) {
                if (i < list.size) { out.add(list[i]); added = true }
            }
            if (!added) break
            i++
        }
        return out
    }

    internal fun chapterNum(title: String): Double? {
        // Prefer the number attached to a chapter keyword: the first
        // number in "Vol 2 Chapter 5" is the volume, not the chapter.
        Regex("""(?i)\b(?:chapter|ch|episode|ep)\.?\s*(\d+(?:\.\d+)?)""")
            .find(title)?.groupValues?.get(1)?.toDoubleOrNull()?.let { return it }
        return Regex("""(\d+(?:\.\d+)?)""").find(title)?.groupValues?.get(1)?.toDoubleOrNull()
    }

    fun sanitizeChapters(list: List<ComicChapter>): List<ComicChapter> {
        if (list.size < 3) {
            return list.mapIndexed { idx, ch -> ch.copy(position = idx + 1) }
        }
        val keyed = list.map { ch -> ch to chapterNum(ch.title) }
            .sortedBy { it.second ?: Double.MAX_VALUE }
        // Keep the provider's real chapter numbers when they parse
        // uniquely: renumbering 1..N made chapter 10.5 / gaps /
        // a list starting at chapter 50 indistinguishable from a
        // different numbering scheme, and cross-provider chapter
        // identity checks compared invented numbers. Only fall back
        // to positional numbers when parsing is ambiguous.
        val parsed = keyed.mapNotNull { it.second }
        val usable = parsed.size == keyed.size &&
            parsed.distinct().size == parsed.size &&
            parsed.all { it == it.toInt().toDouble() && it >= 0 }
        return if (usable) {
            keyed.mapIndexed { idx, (ch, num) ->
                ch.copy(number = num!!.toInt(), position = idx + 1)
            }
        } else {
            keyed.mapIndexed { idx, (ch, _) ->
                ch.copy(number = idx + 1, position = idx + 1)
            }
        }
    }

    /**
     * Positional (1..size) progress for a chapter identity. Returns
     * position to total; identity is never clamped into the total.
     * Unknown identity / no chapter list falls back to treating
     * [chapterNumber] as a legacy positional value.
     */
    internal fun comicProgressPosition(
        chapters: List<ComicChapter>,
        chapterNumber: Int,
        totalChapters: Int
    ): Pair<Int, Int> {
        val total = maxOf(totalChapters, chapters.size).coerceAtLeast(1)
        val idx = chapters.indexOfFirst { it.number == chapterNumber }
        val position = when {
            idx >= 0 -> chapters[idx].position.takeIf { it in 1..total } ?: (idx + 1)
            else -> chapterNumber.coerceIn(1, total)
        }
        return position to total
    }

    /** Resolve a reader entry point: identity first, else position. */
    internal fun resolveComicChapter(
        chapters: List<ComicChapter>,
        chapterNumberOrPosition: Int
    ): ComicChapter? =
        chapters.firstOrNull { it.number == chapterNumberOrPosition }
            ?: chapters.getOrNull(chapterNumberOrPosition - 1)
            ?: chapters.firstOrNull()

    /**
     * Resume resolve with the kind known: an unresolved cloud
     * position must resolve by position only, never identity-first.
     */
    internal fun resolveResumeChapter(
        chapters: List<ComicChapter>,
        chapterOrPosition: Int,
        isPosition: Boolean
    ): ComicChapter? =
        if (isPosition) {
            chapters.getOrNull(chapterOrPosition - 1) ?: chapters.firstOrNull()
        } else {
            resolveComicChapter(chapters, chapterOrPosition)
        }

    /**
     * Identity for a cloud position: the local identity when it
     * still matches, else the loaded chapter at that position,
     * else unresolved (0 to false) until chapters load.
     */
    internal fun cloudProgressIdentity(
        prev: GuestStorage.ComicProgressEntry?,
        chapters: List<ComicChapter>,
        cloudPosition: Int
    ): Pair<Int, Boolean> = when {
        prev != null && !prev.resumeIsPosition &&
            prev.effectivePosition == cloudPosition ->
            prev.currentChapter to true
        else -> chapters.getOrNull(cloudPosition - 1)?.number
            ?.let { it to true } ?: (0 to false)
    }

    /**
     * A lending source's chapter list must agree with the chapters
     * already known: same work by title is not enough when its
     * numbering covers a different range (split parts, restarted
     * numbering). Empty base = nothing to contradict.
     */
    internal fun chapterNumbersAgree(
        base: List<ComicChapter>,
        candidate: List<ComicChapter>
    ): Boolean {
        if (base.isEmpty() || candidate.isEmpty()) return candidate.isNotEmpty()
        val baseNums = base.map { it.number }.toSet()
        val candNums = candidate.map { it.number }.toSet()
        val overlap = baseNums.intersect(candNums).size
        // Most known chapters must exist in the lender under the
        // same number; a near-disjoint set is a different numbering.
        return overlap >= (baseNums.size * 4 + 4) / 5
    }

    /**
     * Chapter-source identity check: a fallback source may only lend
     * chapters when its title is the same work (canonical key equal or
     * strong title score). No match means no chapters, never a guess.
     */
    internal fun pickChapterSourceMatch(
        loadedTitle: String,
        aliases: List<String>,
        candidates: List<ComicItem>,
        loadedType: ComicType? = null
    ): ComicItem? {
        val loadedKey = SearchAliasHelper.canonicalGroupKey(loadedTitle)
        val loadedParts = partNumbers(loadedTitle)
        return candidates.firstOrNull { c ->
            val candidateParts = partNumbers(c.title)
            // Episode/season/part numbers must agree when both sides
            // state them: Episode 1 never lends chapters to Episode 8,
            // even when an episode-free alias scores high.
            val partsAgree = loadedParts.all { (kind, num) ->
                candidateParts[kind]?.let { it == num } ?: true
            } && candidateParts.all { (kind, num) ->
                loadedParts[kind]?.let { it == num } ?: true
            }
            // A manga never lends chapters to the manhwa/novel of
            // the same name when both types are known.
            (loadedType == null || c.type == loadedType) &&
                partsAgree && (SearchAliasHelper.canonicalGroupKey(c.title) == loadedKey ||
                SearchAliasHelper.scoreTitleMatch(c.title, aliases) >= 820)
        }
    }

    internal fun partNumbers(title: String): Map<String, Int> {
        val out = mutableMapOf<String, Int>()
        for (kind in listOf("episode", "season", "part", "chapter")) {
            Regex("""(?i)\b$kind\s*(\d+)""").find(title)?.groupValues?.get(1)
                ?.toIntOrNull()?.let { out[kind] = it }
        }
        return out
    }

    suspend fun loadDetailIfNeeded(comicId: String): ComicItem? {
        if (AgeGate.isAdultItem(comicId) && !AgeGate.isAdult()) return null
        val current = getComicById(comicId) ?: return null
        // Chapters used to be final once loaded: a series that
        // gained chapters never showed them until the process died.
        // Refresh after DETAIL_TTL_MS; the provider detail cache
        // underneath shares the same 6h TTL (LiterateCache
        // apiTtlMsFor), so the refresh can actually see new
        // chapters instead of a 24h-old cached response.
        if (!shouldRefreshDetail(
                current.chapters.isNotEmpty(),
                detailLoadedAtMs[comicId] ?: 0L,
                System.currentTimeMillis()
            )
        ) return current
        if (loadingDetails[comicId] == true) return current

        loadingDetails[comicId] = true
        val detailLoadStartedMs = System.currentTimeMillis()
        return try {
            var loaded = KeiyoushiComicApi.fetchComicDetail(current).let { c ->
                c.copy(chapters = sanitizeChapters(c.chapters))
            }

            // Chapter enrichment from other sources runs in parallel:
            // serially these three searches+details added up to ~7s of
            // timeout budget to every detail open under 180 chapters.
            if (!loaded.id.startsWith("nh_") && !loaded.id.startsWith("ms_") &&
                (loaded.id.startsWith("wt_") || loaded.chapters.size < 180)
            ) {
                val aliases = SearchAliasHelper.getCuratedAliases(loaded.title).take(2)
                val base = loaded
                val candidates = coroutineScope {
                    val sg = async {
                        if (base.id.startsWith("sg_")) null else {
                            val matches = aliases.flatMap { q ->
                                withTimeoutOrNull(2200L) {
                                    ShinigamiApi.searchComics(q, typeFilter = null, page = 1)
                                }.orEmpty()
                            }
                            val best = pickChapterSourceMatch(base.title, aliases, matches, base.type)
                            if (best != null &&
                                (best.estimatedChapters > base.chapters.size || base.chapters.size <= 15)
                            ) {
                                withTimeoutOrNull(3000L) { ShinigamiApi.fetchComicDetail(best) }
                                    ?.let { it.copy(chapters = sanitizeChapters(it.chapters)) }
                            } else null
                        }
                    }
                    val md = async {
                        if (base.id.startsWith("md_")) null else {
                            val matches = aliases.flatMap { q ->
                                withTimeoutOrNull(2500L) {
                                    MangaDexApi.searchComics(q, typeFilter = null, page = 1)
                                }.orEmpty()
                            }
                            val best = pickChapterSourceMatch(base.title, aliases, matches, base.type)
                            if (best != null) {
                                withTimeoutOrNull(3000L) { MangaDexApi.fetchComicDetail(best) }
                                    ?.let { it.copy(chapters = sanitizeChapters(it.chapters)) }
                            } else null
                        }
                    }
                    val wz = async {
                        if (base.id.startsWith("wz_")) null else {
                            val matches = aliases.flatMap { q ->
                                withTimeoutOrNull(2200L) {
                                    WurmzApi.searchComics(q, typeFilter = null)
                                }.orEmpty()
                            }
                            val best = pickChapterSourceMatch(base.title, aliases, matches, base.type)
                            if (best != null &&
                                (best.estimatedChapters > base.chapters.size || base.chapters.size <= 15)
                            ) {
                                withTimeoutOrNull(3000L) { WurmzApi.fetchComicDetail(best) }
                                    ?.let { it.copy(chapters = sanitizeChapters(it.chapters)) }
                            } else null
                        }
                    }
                    val umineko = async {
                        if (base.id.startsWith("km_") ||
                            !base.title.contains("Umineko", ignoreCase = true)
                        ) null else {
                            val matches = withTimeoutOrNull(2500L) {
                                BacaKomikApi.searchComics("Umineko", base.type)
                            }.orEmpty()
                            val best = pickChapterSourceMatch(
                                base.title,
                                listOf(base.title, "Umineko no Naku Koro ni"),
                                matches.filter { it.title.contains("Umineko", ignoreCase = true) }
                            )
                            if (best != null) {
                                withTimeoutOrNull(3000L) { KeiyoushiComicApi.fetchComicDetail(best) }
                                    ?.let { it.copy(chapters = sanitizeChapters(it.chapters)) }
                            } else null
                        }
                    }
                    listOfNotNull(sg.await(), md.await(), wz.await(), umineko.await())
                }
                val bestCandidate = candidates
                    .filter { it.chapters.size > loaded.chapters.size }
                    .filter { chapterNumbersAgree(loaded.chapters, it.chapters) }
                    .maxByOrNull { it.chapters.size }
                if (bestCandidate != null) {
                    loaded = loaded.copy(
                        synopsis = loaded.synopsis.ifBlank { bestCandidate.synopsis },
                        genres = if (bestCandidate.genres.size > loaded.genres.size) {
                            bestCandidate.genres
                        } else loaded.genres,
                        chapters = bestCandidate.chapters
                    )
                }
            }

            if (loaded.synopsis.isBlank() || loaded.synopsis.contains("di LITERATE", ignoreCase = true)) {
                val aniSyn = withTimeoutOrNull(2500L) {
                    SearchAliasHelper.fetchAniListSynopsis(loaded.title)
                }
                if (!aniSyn.isNullOrBlank()) {
                    loaded = loaded.copy(synopsis = aniSyn)
                } else if (loaded.synopsis.isBlank()) {
                    loaded = loaded.copy(synopsis = "Sinopsis belum tersedia dari sumber.")
                }
            }

            val cleanStatus = when {
                loaded.status.equals("Tamat", ignoreCase = true) ||
                    loaded.status.equals("Completed", ignoreCase = true) -> "Completed"
                else -> "Ongoing"
            }
            if (cleanStatus != loaded.status) {
                loaded = loaded.copy(status = cleanStatus)
            }

            // A refresh that came back with fewer chapters (partial
            // provider answer, source down) must not shrink the
            // known list; keep the longer one and retry next TTL.
            if (current.chapters.isNotEmpty() &&
                loaded.chapters.size < current.chapters.size
            ) {
                loaded = loaded.copy(
                    chapters = current.chapters,
                    estimatedChapters = maxOf(
                        loaded.estimatedChapters, current.estimatedChapters
                    )
                )
            }
            comicLookup[comicId] = loaded
            if (loaded.chapters.isNotEmpty()) {
                detailLoadedAtMs[comicId] = System.currentTimeMillis()
            }
            comics = comics.map { if (it.id == comicId) loaded else it }
            if (loaded.chapters.isNotEmpty()) {
                // Chapters are known now: convert an unresolved cloud
                // position into its identity for display/resume.
                val stored = GuestStorage.loadAllComicProgress()
                    .find { it.comicId == comicId }
                if (stored != null && stored.resumeIsPosition) {
                    loaded.chapters.getOrNull(stored.effectivePosition - 1)
                        ?.let { ch ->
                            GuestStorage.saveComicProgressEntry(
                                stored.copy(
                                    currentChapter = ch.number,
                                    currentPosition = stored.effectivePosition,
                                    identityResolved = true
                                )
                            )
                        }
                }
            }
            if (loaded.chapters.isEmpty()) {
                detailErrors[comicId] =
                    (if (comicId.startsWith("ms_")) MangaSusukuApi.lastDetailError else null)
                        ?: com.literate.novel.core.network.ResilientHttp
                            .recentFailureDescription("sumber chapter", detailLoadStartedMs)
                        ?: "Chapter gagal dimuat. Periksa koneksi atau DNS, lalu coba lagi."
            } else {
                detailErrors.remove(comicId)
            }
            if (loaded.chapters.isNotEmpty() && comicBookshelves[comicId] == BookshelfType.READ) {
                val isOngoing = !loaded.status.equals("Tamat", ignoreCase = true) &&
                    !loaded.status.equals("Completed", ignoreCase = true) &&
                    !loaded.status.equals("Finished", ignoreCase = true)
                if (isOngoing) {
                    val prevProg = GuestStorage.loadAllComicProgress().find { it.comicId == comicId }
                    val newTotal = loaded.chapters.size
                    if (prevProg != null && (newTotal > prevProg.totalChapters || prevProg.effectivePosition < newTotal)) {
                        updateComicBookshelf(loaded, BookshelfType.CURRENTLY_READING)
                        val updatedAtMs = System.currentTimeMillis()
                        GuestStorage.saveComicProgressEntry(
                            prevProg.copy(totalChapters = newTotal, updatedAt = updatedAtMs)
                        )
                        SupabaseSync.pushReadingProgress(
                            "comic", comicId, prevProg.effectivePosition, newTotal,
                            clientUpdatedAtMs = updatedAtMs
                        )
                    }
                }
            }
            loaded
        } finally {
            loadingDetails[comicId] = false
        }
    }
}
