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
    // Consecutive genre/status pages with no visible match;
    // caps load-more when a filter matches nothing (or only
    // non-matching titles) instead of paging forever.
    private var filterEmptyPages = 0

    /** Filtered-catalog pages scanned per load call. */
    private const val MAX_FILTER_SCAN_PAGES = 12
    private val detailLoadedAtMs = mutableMapOf<String, Long>()

    // Reset, pull-to-refresh, and load-more serialize here: without
    // it a refresh and a debounced reset (or a load-more queued
    // behind a filter change) interleave their page/list mutations
    // and append pages from two different keys.
    private val catalogMutex = Mutex()

    private val loadingDetails = mutableStateMapOf<String, Boolean>()
    private val comicLookup = mutableMapOf<String, ComicItem>()
    private val repoScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    // Collaborators extracted from this god object; plain classes
    // owned here, never new singletons. Public API and behavior
    // below delegate unchanged.
    private val chapterResolver = ComicChapterResolver()
    private val catalogRules = ComicCatalogRules()
    private val searchEngine = ComicSearchEngine { registerComics(it) }
    private val catalogFetcher = ComicCatalogFetcher(repoScope, catalogRules)
    private val chapterEnrichment = ComicChapterEnrichment(chapterResolver)
    private val cloudProgressMerger = ComicCloudProgressMerger(
        repoScope = repoScope,
        chapterResolver = chapterResolver,
        getComicById = { getComicById(it) },
        ensureComicRegistered = { ensureComicRegistered(it) },
        updateLookup = { id, transform ->
            comicLookup[id]?.let { comicLookup[id] = transform(it) }
        }
    )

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

    /**
     * Re-read comic shelves/metas from [GuestStorage] after an
     * out-of-band write (backup restore).
     */
    fun reloadGuestShelves() {
        comicBookshelves = GuestStorage.loadComicBookshelves()
        registerComics(GuestStorage.loadBookmarkedComicMetas())
    }

    fun removeComicProgress(comicId: String) {
        GuestStorage.removeComicProgressEntry(comicId)
        SupabaseSync.deleteReadingProgress("comic", comicId)
    }

    fun getComicBookshelf(comicId: String): BookshelfType? = comicBookshelves[comicId]

    fun updateComicBookshelf(comic: ComicItem, shelf: BookshelfType?) {
        val normalized = comic.normalizedComic()
        comicLookup[normalized.id] = normalized
        val next = comicBookshelves.toMutableMap()
        if (shelf == null) {
            next.remove(comic.id)
            GuestStorage.removeComicProgressEntry(comic.id)
            SupabaseSync.deleteReadingProgress("comic", comic.id)
        } else {
            next[comic.id] = shelf
            GuestStorage.saveBookmarkedComicMeta(normalized)
        }
        comicBookshelves = next
        GuestStorage.saveComicBookshelves(next, durable = shelf == null)
        SupabaseSync.pushCollectionItem(
            "comic", normalized.id, normalized.title, normalized.coverUrl, shelf
        )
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
                updatedAt = updatedAtMs,
                // Path backstop for resume: identities can be
                // renumbered by a provider refresh, paths cannot.
                chapterPath = comic.chapters
                    .firstOrNull { it.number == currentChapter }
                    ?.path.orEmpty()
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
        return ids.mapNotNull { getComicById(it) }
    }

    fun clearLocalCollections() {
        comicBookshelves = emptyMap()
        comicLookup.clear()
        // Account change: loaded chapters must not survive into
        // the guest/next account, and the catalog must not
        // early-return as fresh with the previous account's list.
        comics = comics.map { it.copy(chapters = emptyList()) }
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
        val visibleItems = normalizeComics(items)
        val visibleShelves = shelves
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

    fun cleanComicTitle(raw: String): String =
        cloudProgressMerger.cleanComicTitle(raw)

    fun applyCloudReadingProgress(rawEntries: List<GuestStorage.ComicProgressEntry>) =
        cloudProgressMerger.applyCloudReadingProgress(rawEntries)

    fun isLoadingDetail(comicId: String): Boolean = loadingDetails[comicId] == true

    private val detailErrors = mutableStateMapOf<String, String>()
    fun detailError(comicId: String): String? = detailErrors[comicId]

    fun getComicById(id: String): ComicItem? =
        (comics.find { it.id == id } ?: comicLookup[id])
            ?.normalizedComic()

    fun registerComics(items: List<ComicItem>) {
        val normalized = items.map { it.normalizedComic() }
        for (c in normalized) comicLookup[c.id] = c
    }

    /**
     * Seed the lookup so a notification/deep-link target can
     * open its detail screen even when no catalog page has
     * loaded it this process: bookmarked meta first, then the
     * progress entry. False when nothing local knows the id.
     */
    fun seedComicForDetail(comicId: String): Boolean {
        if (getComicById(comicId) != null) return true
        GuestStorage.loadBookmarkedComicMetas()
            .firstOrNull { it.id == comicId }
            ?.let { registerComics(listOf(it)) }
        if (getComicById(comicId) != null) return true
        GuestStorage.loadAllComicProgress()
            .firstOrNull { it.comicId == comicId }
            ?.let { ensureComicRegistered(it) }
        return getComicById(comicId) != null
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
                status = "Unknown",
                genres = emptyList(),
                estimatedChapters = entry.totalChapters
            )
        }
    }

    suspend fun searchComicsRanked(
        query: String,
        typeFilter: ComicType? = null
    ): List<ComicItem> = searchEngine.searchComicsRanked(query, typeFilter)

    suspend fun searchComicsRankedOutcome(
        query: String,
        typeFilter: ComicType? = null
    ): ComicSearchOutcome =
        searchEngine.searchComicsRankedOutcome(query, typeFilter)

    // Catalog rules live in ComicCatalogRules; delegation keeps
    // call sites and tests identical.
    internal fun mergeCatalogPage(
        existing: List<ComicItem>,
        fetched: List<ComicItem>,
        reset: Boolean
    ): ComicCatalogRules.CatalogPageMerge =
        catalogRules.mergeCatalogPage(existing, fetched, reset)

    internal fun catalogSubPage(currentPage: Int): Int =
        catalogRules.catalogSubPage(currentPage)

    internal fun shouldReuseCatalog(
        key: String,
        lastKey: String,
        hasItems: Boolean,
        lastSuccessAtMs: Long,
        nowMs: Long
    ): Boolean = catalogRules.shouldReuseCatalog(
        key, lastKey, hasItems, lastSuccessAtMs, nowMs
    )

    internal fun catalogKey(
        typeFilter: ComicType?,
        query: String,
        genre: String,
        status: String
    ): String = catalogRules.catalogKey(
        typeFilter, query, genre, status
    )

    internal fun shouldApplyAdultCatalog(
        capturedGeneration: Int,
        currentGeneration: Int,
        capturedKey: String,
        currentKey: String
    ): Boolean = catalogRules.shouldApplyAdultCatalog(
        capturedGeneration, currentGeneration,
        capturedKey, currentKey
    )

    internal fun shouldStampAdultCatalog(
        reset: Boolean,
        adultComplete: Boolean,
        ordinaryFetched: Boolean
    ): Boolean = catalogRules.shouldStampAdultCatalog(
        reset, adultComplete, ordinaryFetched
    )

    internal val DETAIL_TTL_MS: Long
        get() = catalogRules.DETAIL_TTL_MS

    internal fun shouldRefreshDetail(
        hasChapters: Boolean,
        loadedAtMs: Long,
        nowMs: Long
    ): Boolean = catalogRules.shouldRefreshDetail(
        hasChapters, loadedAtMs, nowMs
    )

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
        val key = catalogKey(typeFilter, query, genre, status)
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
                val cached = normalizeComics(CatalogCache.load(key))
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
                val outcome = searchComicsRankedOutcome(query, typeFilter)
                val ranked = normalizeComics(outcome.items)
                if (myReq != activeReqId) return
                comics = ranked
                hasMoreCatalog = false
                // Partial provider results display, but must not
                // stamp the catalog fresh: same-key re-entry has
                // to retry the missing providers.
                if (outcome.complete) markCatalogSuccess()
                return
            }

            if (genre != "Semua" || status != "Semua") {
                // Honest filter: only sources whose catalog rows
                // state real genre/status can match. KomikIndo
                // list rows state neither (they used to echo the
                // requested filter onto every item), so the
                // filter runs over Kiryuu + Shinigami rows.
                //
                // Scan forward inside this call until a page
                // adds a visible match: stopping after a few
                // matchless pages (or on a duplicate-only match
                // page) made every later matching page
                // unreachable. The scan is bounded per call;
                // exhausting it with raw rows still arriving
                // keeps hasMore so load-more continues the scan
                // instead of declaring the catalog over.
                var nextPage = if (reset) 1 else currentPage + 1
                if (reset) filterEmptyPages = 0
                var scanned = 0
                while (true) {
                    val raw = coroutineScope {
                        val ky = async {
                            withTimeoutOrNull(2500L) {
                                KiryuuApi.fetchCatalog(typeFilter, page = nextPage)
                            }.orEmpty()
                        }
                        val sg = async {
                            withTimeoutOrNull(2200L) {
                                ShinigamiApi.fetchCatalog(typeFilter, page = nextPage)
                            }.orEmpty()
                        }
                        ky.await() + sg.await()
                    }
                    if (myReq != activeReqId) return
                    scanned++
                    val fetched = normalizeComics(raw)
                        .filter { matchesComicFilter(it, genre, status) }
                    val merge = mergeCatalogPage(comics, fetched, reset)
                    registerComics(merge.items)
                    comics = merge.items
                    currentPage = nextPage
                    when {
                        merge.hasMore -> {
                            filterEmptyPages = 0
                            hasMoreCatalog = true
                            markCatalogSuccess()
                            return
                        }
                        raw.isEmpty() -> {
                            // Both sources dry: catalog over.
                            hasMoreCatalog = false
                            return
                        }
                        scanned >= MAX_FILTER_SCAN_PAGES -> {
                            filterEmptyPages += scanned
                            hasMoreCatalog = true
                            markCatalogSuccess()
                            return
                        }
                        else -> nextPage++
                    }
                }
            }

            val pagesToFetch = if (reset) {
                (1..4).toList()
            } else {
                listOf(currentPage + 1, currentPage + 2, currentPage + 3)
            }


            // Rows held before this fetch: progressive
            // publishes append the page as sources land, so
            // the final merge alone cannot tell a fresh page
            // from a duplicate-only one.
            // Reset always advances past its fetched pages,
            // even when they duplicate the cached rows shown
            // meanwhile; only appends need the duplicate stop.
            val preFetchIds = if (reset) {
                emptySet()
            } else {
                comics.map { it.id }.toSet()
            }
            val fetchResult = catalogFetcher.fetch(
                typeFilter, reset, pagesToFetch, currentPage,
                isCurrent = { myReq == activeReqId },
                onProgress = { partial ->
                    // Progressive publish: rows land as each
                    // source completes instead of waiting for
                    // the slowest. No pagination/TTL/cache
                    // decision here; the final publish below
                    // owns those. Only grow the visible list,
                    // so a partial never shrinks cached rows
                    // already on screen during a reset.
                    if (myReq == activeReqId) {
                        val normalized = normalizeComics(partial)
                        val merge = mergeCatalogPage(
                            comics, normalized, reset
                        )
                        if (merge.items.size > comics.size) {
                            registerComics(merge.items)
                            comics = merge.items
                        }
                    }
                }
            ) ?: return
            val fetched = normalizeComics(fetchResult.fetched)
            val adultDeferred = fetchResult.adultDeferred
            if (fetched.isNotEmpty()) {
                val merge = mergeCatalogPage(comics, fetched, reset)
                registerComics(merge.items)
                comics = merge.items
                val hasMore = catalogRules.hasMoreAfterProgressive(
                    preFetchIds, fetched
                )
                if (hasMore) currentPage = pagesToFetch.last()
                if (cacheable && reset) CatalogCache.store(key, merge.items)
                // CatalogCache.store suspends: a superseded reset must not
                // overwrite the active request's pagination decision.
                if (myReq == activeReqId) hasMoreCatalog = hasMore
                markCatalogSuccess()
            } else {
                // Network empty: cached rows (if shown) stay as fallback,
                // but they are not a fresh catalog — the finally below
                // leaves the TTL unstamped so the next same-key reset
                // retries the network instead of early-returning.
                hasMoreCatalog = false
            }
            val adultJob = adultDeferred
            val ordinaryFetched = fetched.isNotEmpty()
            if (adultJob != null && myReq == activeReqId) {
                val capturedGeneration = catalogGeneration
                repoScope.launch {
                    val adultResult = try {
                        adultJob.await()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppLog.swallowed("ComicRepository", e)
                        ComicCatalogFetcher.AdultResult(
                            emptyList(), complete = false
                        )
                    }
                    val adultNormalized =
                        normalizeComics(adultResult.items)
                    // An adult source that failed/timed out leaves
                    // the catalog incomplete: display what landed,
                    // but clear the freshness stamp and skip the
                    // cache store so same-key re-entry retries the
                    // missing source instead of reusing this page.
                    suspend fun clearStampIfIncomplete() {
                        if (adultResult.complete) return
                        catalogMutex.withLock {
                            if (shouldApplyAdultCatalog(
                                    capturedGeneration,
                                    catalogGeneration,
                                    key, lastQueryKey
                                )
                            ) {
                                lastCatalogAtMs = 0L
                            }
                        }
                    }
                    if (adultNormalized.isEmpty()) {
                        clearStampIfIncomplete()
                        return@launch
                    }
                    catalogMutex.withLock {
                        if (!shouldApplyAdultCatalog(
                                capturedGeneration, catalogGeneration,
                                key, lastQueryKey
                            )
                        ) return@withLock
                        val merge = mergeCatalogPage(comics, adultNormalized, reset = false)
                        if (merge.items.size == comics.size) {
                            if (!adultResult.complete) {
                                lastCatalogAtMs = 0L
                            }
                            return@withLock
                        }
                        registerComics(merge.items)
                        comics = merge.items
                        // New adult rows prove pagination is alive
                        // even when the fast page was empty or
                        // duplicate-only and stopped it (reset or
                        // load-more); advance past this page so the
                        // next append reaches later adult pages.
                        hasMoreCatalog = true
                        currentPage = maxOf(currentPage, pagesToFetch.last())
                        if (catalogRules.shouldStampAdultCatalog(
                                reset, adultResult.complete,
                                ordinaryFetched
                            )
                        ) {
                            lastCatalogAtMs = System.currentTimeMillis()
                            if (cacheable) CatalogCache.store(key, merge.items)
                        } else if (!adultResult.complete ||
                            (reset && !ordinaryFetched)
                        ) {
                            // Incomplete adult result (reset or
                            // load-more) or an adult-only reset:
                            // a source page was skipped, so
                            // freshness must not survive.
                            lastCatalogAtMs = 0L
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



    // Chapter identity/numbering rules live in
    // ComicChapterResolver; delegation keeps call sites identical.
    internal fun chapterNum(title: String): Double? =
        chapterResolver.chapterNum(title)

    fun sanitizeChapters(list: List<ComicChapter>): List<ComicChapter> =
        chapterResolver.sanitizeChapters(list)

    internal fun comicProgressPosition(
        chapters: List<ComicChapter>,
        chapterNumber: Int,
        totalChapters: Int
    ): Pair<Int, Int> = chapterResolver.comicProgressPosition(
        chapters, chapterNumber, totalChapters
    )

    internal fun resolveComicChapter(
        chapters: List<ComicChapter>,
        chapterNumberOrPosition: Int
    ): ComicChapter? = chapterResolver.resolveComicChapter(
        chapters, chapterNumberOrPosition
    )

    internal fun resolveResumeChapter(
        chapters: List<ComicChapter>,
        chapterOrPosition: Int,
        isPosition: Boolean,
        chapterPath: String = ""
    ): ComicChapter? = chapterResolver.resolveResumeChapter(
        chapters, chapterOrPosition, isPosition, chapterPath
    )

    internal fun cloudProgressIdentity(
        prev: GuestStorage.ComicProgressEntry?,
        chapters: List<ComicChapter>,
        cloudPosition: Int
    ): Pair<Int, Boolean> = chapterResolver.cloudProgressIdentity(
        prev, chapters, cloudPosition
    )

    internal fun chapterNumbersAgree(
        base: List<ComicChapter>,
        candidate: List<ComicChapter>
    ): Boolean = chapterResolver.chapterNumbersAgree(base, candidate)

    internal fun pickChapterSourceMatch(
        loadedTitle: String,
        aliases: List<String>,
        candidates: List<ComicItem>,
        loadedType: ComicType? = null
    ): ComicItem? = chapterResolver.pickChapterSourceMatch(
        loadedTitle, aliases, candidates, loadedType
    )

    internal fun partNumbers(title: String): Map<String, Int> =
        chapterResolver.partNumbers(title)

    suspend fun loadDetailIfNeeded(comicId: String): ComicItem? {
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


            loaded = chapterEnrichment.enrich(loaded)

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

            // Normalize known synonyms only; Unknown stays
            // Unknown instead of being stamped Ongoing.
            val cleanStatus = when {
                loaded.status.equals("Tamat", ignoreCase = true) ||
                    loaded.status.equals("Complete", ignoreCase = true) ||
                    loaded.status.equals("Completed", ignoreCase = true) -> "Completed"
                loaded.status.equals("Berjalan", ignoreCase = true) ||
                    loaded.status.equals("Publishing", ignoreCase = true) -> "Ongoing"
                loaded.status.isBlank() -> current.status
                else -> loaded.status
            }
            loaded = loaded.copy(
                status = cleanStatus,
                // Detail/enrichment must not drop the adult flag
                // or a known author.
                isAdult = loaded.normalizedComic().isAdult || current.isAdult,
                author = loaded.author.ifBlank { current.author },
                genres = loaded.normalizedComic().genres
                    .ifEmpty { current.genres }
            )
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
                                    identityResolved = true,
                                    chapterPath = ch.path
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
