package com.literate.novel.data

import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/** Where a loaded chapter's text came from, for honest labelling
 * and download provenance. VoxNexus is the only translator. */
enum class ChapterProvenance { VOX, ORIGINAL, UNKNOWN }

/**
 * Loaded chapter text plus its translation honesty: [notice] is
 * shown in the reader when the text is not a VoxNexus
 * translation the user asked for, and [translationFailed] tells
 * downloads not to store the text as a finished translation.
 */
data class LoadedChapter(
    val text: String?,
    val notice: String? = null,
    val provenance: ChapterProvenance =
        ChapterProvenance.ORIGINAL,
    val translationFailed: Boolean = false,
)

/**
 * Detail replaces the catalog row, but a parser that leaves a
 * field at its default (Unknown status/author, placeholder
 * genre/synopsis, zero rating/year, isAdult=false) must not
 * erase catalog metadata or the adult gate (provider audit
 * 1 Jan 2027: LightNovelsTranslations detail did exactly that).
 */
internal fun mergeNovelDetail(catalog: Novel, detail: Novel): Novel {
    fun placeholderGenres(g: List<String>) =
        g.isEmpty() || g.all { it == "Novel" || it == "Light Novel" }
    fun genericSynopsis(s: String) = s.isBlank() ||
        (s.startsWith("Novel dari ") &&
            s.endsWith("dibaca langsung dari sumbernya."))
    return detail.copy(
        title = detail.title.ifBlank { catalog.title },
        coverUrl = detail.coverUrl.ifBlank { catalog.coverUrl },
        rating = if (detail.rating > 0) detail.rating else catalog.rating,
        totalVotes = if (detail.totalVotes > 0) {
            detail.totalVotes
        } else catalog.totalVotes,
        status = if (detail.status.isBlank() ||
            detail.status == "Unknown"
        ) catalog.status else detail.status,
        chapters = if (detail.chapters > 0) {
            detail.chapters
        } else catalog.chapters,
        genres = if (placeholderGenres(detail.genres) &&
            !placeholderGenres(catalog.genres)
        ) catalog.genres else detail.genres,
        author = if (detail.author.isBlank() ||
            detail.author == "Unknown"
        ) catalog.author else detail.author,
        originalLanguage = detail.originalLanguage
            .ifBlank { catalog.originalLanguage },
        releaseYear = if (detail.releaseYear > 0) {
            detail.releaseYear
        } else catalog.releaseYear,
        synopsis = if (genericSynopsis(detail.synopsis) &&
            !genericSynopsis(catalog.synopsis)
        ) catalog.synopsis else detail.synopsis,
        originalTitle = detail.originalTitle
            .ifBlank { catalog.originalTitle },
        isAdult = detail.isAdult || catalog.isAdult
    )
}

/**
 * Chapter list and content loading extracted verbatim from
 * [NovelRepository]: provider dispatch by id and by exact
 * allowlisted host, Syosetsu paging, in-flight dedupe. The novel
 * lists and settings stay owned by NovelRepository and are reached
 * through the explicit provider/setter callbacks below.
 */
internal class ChapterLoader(
    private val repoScope: CoroutineScope,
    private val getNovelById: (String) -> Novel?,
    private val applySavedState: (Novel) -> Novel,
    private val reconcileOngoingShelfOnChapterUpdate: (String, Int) -> Unit,
    private val novelsProvider: () -> List<Novel>,
    private val novelsSetter: (List<Novel>) -> Unit,
    private val remoteNovelsProvider: () -> List<Novel>,
    private val remoteNovelsSetter: (List<Novel>) -> Unit,
    private val appSettingsProvider: () -> AppSettings,
    private val onDetailLoaded: (String, Novel) -> Unit = { _, _ -> }
) {
    private var novels: List<Novel>
        get() = novelsProvider()
        set(value) = novelsSetter(value)
    private var remoteNovels: List<Novel>
        get() = remoteNovelsProvider()
        set(value) = remoteNovelsSetter(value)
    private val appSettings: AppSettings get() = appSettingsProvider()

    private val inflightChapterJobs = ConcurrentHashMap<String, Deferred<Boolean>>()
    // In-flight chapter content by novel+chapter+translate setting:
    // preload, auto-append and a direct open of the same chapter
    // share one fetch/parse/translate instead of duplicating the
    // whole load (ANR audit 22 Dec 2026: preload and append ran
    // the same chapter twice). The translate setting is part of
    // the key so a download queued after Auto Translate is turned
    // off never joins (and stores) a translated reader load.
    // Foreground callers joining a preload register as partial
    // subscribers and still receive progressive text.
    private class InflightContent {
        val partialSubscribers =
            java.util.Collections.synchronizedList(
                mutableListOf<(String) -> Unit>()
            )
        lateinit var deferred: Deferred<LoadedChapter>
    }
    private val inflightContentJobs =
        ConcurrentHashMap<String, InflightContent>()
    private val inflightContentLock = Any()
    private val loadingChapterNovels = mutableStateMapOf<String, Boolean>()
    // Visible chapter-list failure per novel, mirroring
    // ComicRepository.detailErrors: a failed detail load used
    // to end as a silent empty list with no retry on the page
    // (IndoWebNovel spinner, 24 Dec 2026).
    private val chapterLoadErrors = mutableStateMapOf<String, String>()
    private val loadedChapterPages = mutableMapOf<String, Int>()
    private val hasMoreChaptersMap = mutableStateMapOf<String, Boolean>()

    fun isLoadingChaptersFor(novelId: String): Boolean = loadingChapterNovels[novelId] == true
    fun chapterLoadErrorFor(novelId: String): String? = chapterLoadErrors[novelId]
    fun hasMoreChapters(novelId: String): Boolean = hasMoreChaptersMap[novelId] == true

    /**
     * Load the chapter list (and detail metadata) for [novelId].
     * Replacement providers return detail + chapters in one fetch;
     * Syosetsu pages its chapter list. Ids from removed providers
     * resolve to nothing: saved progress for them stays stored but
     * never renders or crashes.
     */
    suspend fun loadChaptersIfNeeded(
        novelId: String,
        loadNextPage: Boolean = false
    ): Boolean {
        val target = getNovelById(novelId) ?: return false
        // Locked gate: adult-signalled titles and whole-gated
        // providers do not load detail/chapters.
        if (!AgeGate.isAdult() &&
            (target.isAdult || AgeGate.isAdultItem(novelId))
        ) {
            // Honest gate state, not a silent empty list that
            // reads as a provider failure (Mushoku, 30 Dec 2026).
            chapterLoadErrors[novelId] =
                "Judul ini berating 18+. Verifikasi tanggal " +
                "lahir di Profil untuk membuka daftar chapter."
            return false
        }
        // Gate allows access now: a retained 18+ error from the
        // locked period is stale on every return path below
        // (cached chapters, in-flight job, bundled preset list),
        // not only on a fresh fetch.
        if (chapterLoadErrors[novelId]?.contains("18+") == true) {
            chapterLoadErrors.remove(novelId)
        }
        val provider = NovelProviders.byId(novelId)
        if (provider != null) {
            if (target.chaptersList.isNotEmpty() && !loadNextPage) {
                chapterLoadErrors.remove(novelId)
                return true
            }
            if (loadNextPage) return false // detail fetch is complete
            inflightChapterJobs[novelId]?.let { activeJob ->
                if (activeJob.isActive) return activeJob.await()
            }
            loadingChapterNovels[novelId] = true
            chapterLoadErrors.remove(novelId)
            val loadStartedMs = System.currentTimeMillis()
            val deferred = repoScope.async {
                try {
                    val detail = withTimeoutOrNull(45000L) {
                        runCatching {
                            provider.fetchDetail(provider.slugOf(novelId))
                        }.getOrNull()
                    }
                    withContext(Dispatchers.Main) {
                        if (detail != null &&
                            (detail.isAdult || target.isAdult)
                        ) {
                            AgeGate.rememberAdultItems(
                                listOf(novelId)
                            )
                        }
                        if (detail != null && !AgeGate.isAdult() &&
                            detail.isAdult
                        ) {
                            chapterLoadErrors[novelId] =
                                "Judul ini berating 18+. Verifikasi tanggal " +
                                "lahir di Profil untuk membuka daftar chapter."
                            // Adult signal only visible in detail
                            // (e.g. RanahNovel Mature genre): mark
                            // the entry, install no chapters.
                            val marker: (Novel) -> Novel = { n ->
                                if (n.id == novelId) {
                                    // Drop retained chapter rows:
                                    // titles/URLs loaded before the
                                    // adult signal arrived must not
                                    // stay reachable while locked.
                                    n.copy(
                                        isAdult = true,
                                        chaptersList = emptyList(),
                                        lockedChapters = emptyList()
                                    )
                                } else n
                            }
                            novels = novels.map(marker)
                            remoteNovels = remoteNovels.map(marker)
                            false
                        } else if (detail != null &&
                            detail.chaptersList.isNotEmpty()
                        ) {
                            chapterLoadErrors.remove(novelId)
                            // Source-number migration runs
                            // against the complete detail list
                            // before it installs.
                            onDetailLoaded(novelId, detail)
                            hasMoreChaptersMap[novelId] = false
                            val updater: (Novel) -> Novel = { n ->
                                if (n.id == novelId) {
                                    applySavedState(
                                        mergeNovelDetail(n, detail)
                                    )
                                } else n
                            }
                            novels = novels.map(updater)
                            remoteNovels = remoteNovels.map(updater)
                            // Same unit as stored progress total:
                            // sparse last number, not visible count.
                            reconcileOngoingShelfOnChapterUpdate(
                                novelId,
                                maxOf(
                                    detail.chapters,
                                    detail.chaptersList
                                        .lastOrNull()?.number ?: 0
                                )
                            )
                            true
                        } else {
                            chapterLoadErrors[novelId] =
                                com.literate.novel.core.network
                                    .ResilientHttp
                                    .recentFailureDescription(
                                        provider.displayName,
                                        loadStartedMs
                                    )
                                    ?: "Daftar chapter gagal dimuat " +
                                    "dari ${provider.displayName}. " +
                                    "Periksa koneksi, lalu coba lagi."
                            false
                        }
                    }
                } finally {
                    withContext(Dispatchers.Main) {
                        loadingChapterNovels[novelId] = false
                        inflightChapterJobs.remove(novelId)
                    }
                }
            }
            inflightChapterJobs[novelId] = deferred
            return deferred.await()
        }
        if (novelId.startsWith("syo_")) {
            val ncode = novelId.removePrefix("syo_")
            inflightChapterJobs[novelId]?.let { activeJob ->
                if (activeJob.isActive) return activeJob.await()
            }
            val currentPage = loadedChapterPages[novelId] ?: 0
            if (!loadNextPage && currentPage > 0) {
                chapterLoadErrors.remove(novelId)
                return true
            }
            if (loadNextPage && hasMoreChaptersMap[novelId] == false) return false
            val nextPage = currentPage + 1
            loadingChapterNovels[novelId] = true
            chapterLoadErrors.remove(novelId)
            val loadStartedMs = System.currentTimeMillis()
            val deferred = repoScope.async {
                try {
                    val (chList, hasMore) = withTimeoutOrNull(12000L) {
                        SyosetsuApi.fetchChapters(ncode, page = nextPage)
                    } ?: (emptyList<ChapterItem>() to false)
                    withContext(Dispatchers.Main) {
                        if (chList.isNotEmpty()) {
                            chapterLoadErrors.remove(novelId)
                            loadedChapterPages[novelId] = nextPage
                            hasMoreChaptersMap[novelId] = hasMore
                            val updater: (Novel) -> Novel = { n ->
                                if (n.id == novelId) {
                                    val byNum = LinkedHashMap<Int, ChapterItem>()
                                    for (c in n.chaptersList) byNum[c.number] = c
                                    for (c in chList) byNum[c.number] = c
                                    for (num in 1..n.chapters) {
                                        if (!byNum.containsKey(num)) {
                                            byNum[num] = ChapterItem(
                                                num,
                                                "Chapter $num",
                                                "—",
                                                "8 min read",
                                                externalUrl =
                                                    "https://ncode.syosetu.com/$ncode/$num/"
                                            )
                                        }
                                    }
                                    n.copy(
                                        chaptersList = byNum.values
                                            .sortedBy { it.number }
                                    )
                                } else n
                            }
                            novels = novels.map(updater)
                            remoteNovels = remoteNovels.map(updater)
                            repoScope.launch {
                                val translated = SyosetsuApi
                                    .translateChapterTitlesInBackground(
                                        ncode, nextPage, chList
                                    )
                                if (!translated.isNullOrEmpty()) {
                                    withContext(Dispatchers.Main) {
                                        val titleUpdater: (Novel) -> Novel = { n ->
                                            if (n.id == novelId) {
                                                val byNum =
                                                    LinkedHashMap<Int, ChapterItem>()
                                                for (c in n.chaptersList) {
                                                    byNum[c.number] = c
                                                }
                                                for (c in translated) {
                                                    byNum[c.number] = c
                                                }
                                                n.copy(
                                                    chaptersList = byNum.values
                                                        .sortedBy { it.number }
                                                )
                                            } else n
                                        }
                                        novels = novels.map(titleUpdater)
                                        remoteNovels = remoteNovels.map(titleUpdater)
                                    }
                                }
                            }
                            true
                        } else {
                            // Only a first-page failure is a
                            // visible empty list; a later page
                            // failing keeps the loaded chapters.
                            if (currentPage == 0) {
                                chapterLoadErrors[novelId] =
                                    com.literate.novel.core.network
                                        .ResilientHttp
                                        .recentFailureDescription(
                                            "Syosetsu", loadStartedMs
                                        )
                                        ?: "Daftar chapter gagal " +
                                        "dimuat dari Syosetsu. " +
                                        "Periksa koneksi, lalu " +
                                        "coba lagi."
                            }
                            false
                        }
                    }
                } finally {
                    withContext(Dispatchers.Main) {
                        loadingChapterNovels[novelId] = false
                        inflightChapterJobs.remove(novelId)
                    }
                }
            }
            inflightChapterJobs[novelId] = deferred
            return deferred.await()
        }
        // Bundled entries with a preset chapter list (Scribd) and
        // ids from removed providers land here.
        return target.chaptersList.isNotEmpty()
    }

    /** Locked gate + adult signal on this title. */
    private fun gateBlocks(novelId: String): Boolean =
        !AgeGate.isAdult() &&
            (AgeGate.isAdultItem(novelId) ||
                getNovelById(novelId)?.isAdult == true)

    suspend fun loadChapterContent(
        novelId: String,
        chapter: ChapterItem,
        onPartial: ((String) -> Unit)? = null
    ): LoadedChapter {
        // Locked gate never serves adult chapter bodies, even
        // from a stale library entry.
        if (gateBlocks(novelId)) return LoadedChapter(null)
        val autoTranslate = appSettings.autoTranslateId
        // Source URL in the key: same ordinal can name a
        // different source chapter after a catalog shift, and a
        // joiner must never receive another chapter's load.
        val key = "$novelId#${chapter.number}#$autoTranslate#" +
            LiterateCache.sha256Hex(chapter.externalUrl.orEmpty())
        val inflight = synchronized(inflightContentLock) {
            inflightContentJobs[key]
                ?.takeIf { it.deferred.isActive }
                ?: InflightContent().also { created ->
                    inflightContentJobs[key] = created
                    created.deferred = repoScope.async {
                        loadChapterContentInternal(
                            novelId, chapter, autoTranslate
                        ) { partial ->
                            // No partial text after a mid-load
                            // gate lock either. Fan out to every
                            // foreground caller that joined, not
                            // only the creator.
                            if (!gateBlocks(novelId)) {
                                val subscribers = synchronized(
                                    created.partialSubscribers
                                ) {
                                    created.partialSubscribers.toList()
                                }
                                subscribers.forEach { it(partial) }
                            }
                        }
                    }
                    created.deferred.invokeOnCompletion {
                        inflightContentJobs.remove(key, created)
                    }
                }
        }
        if (onPartial != null) {
            inflight.partialSubscribers += onPartial
        }
        try {
            // Awaiting a shared load: cancelling this caller
            // (leaving the reader) does not cancel the load other
            // callers still need.
            val loaded = inflight.deferred.await()
            // The gate may have locked (logout) or the adult
            // signal may have landed while the load ran: the
            // entry check alone would still hand the body to
            // this caller.
            return if (gateBlocks(novelId)) {
                LoadedChapter(null)
            } else {
                loaded
            }
        } finally {
            if (onPartial != null) {
                inflight.partialSubscribers -= onPartial
            }
        }
    }

    /** True when this chapter's source text is not Indonesian. */
    private fun needsTranslation(
        novelId: String,
        chapter: ChapterItem
    ): Boolean {
        val extUrl = chapter.externalUrl.orEmpty()
        if (extUrl.startsWith("scribd://888585392/")) return true
        // Kaori [ENG] series: provider is Indonesian overall,
        // the per-title language carries the English signal.
        val novelLanguage = getNovelById(novelId)
            ?.originalLanguage.orEmpty()
        if (novelLanguage.startsWith("English")) return true
        if (extUrl.isBlank()) return false
        return isAllowedHost(extUrl, SyosetsuApi.ALLOWED_HOSTS) ||
            NovelProviders.byHost(extUrl)?.needsTranslation == true
    }

    private suspend fun loadChapterContentInternal(
        novelId: String,
        chapter: ChapterItem,
        autoTranslate: Boolean,
        onPartial: ((String) -> Unit)? = null
    ): LoadedChapter = withContext(Dispatchers.IO) {
        if (gateBlocks(novelId)) return@withContext LoadedChapter(null)
        // Provider fetch + HTML parse + translation never run on
        // the caller's thread: ReaderViewModel calls from the
        // main thread, and parsing a large chapter page there
        // froze the reader (ANR, 22 Dec 2026). onPartial is
        // dispatched to Main by AutoTranslator itself.
        val needs = needsTranslation(novelId, chapter)
        // Downloaded text wins even for removed providers: what
        // the user already saved stays readable offline. Its
        // provenance marker decides the honesty label: downloads
        // from before VoxNexus-only may hold a fallback-engine
        // translation, and nothing may claim otherwise.
        val downloaded = DownloadManager
            .getDownloadedNovelChapterText(
                novelId, chapter.number, chapter.externalUrl
            )
        if (downloaded != null) {
            val engine = DownloadManager
                .getDownloadedChapterEngine(novelId, chapter.number)
            when {
                !needs || !autoTranslate ->
                    return@withContext LoadedChapter(
                        downloaded,
                        // A missing marker stays UNKNOWN:
                        // relabelling a legacy copy ORIGINAL
                        // would let a re-download persist that
                        // false provenance forever.
                        provenance = when (engine) {
                            "vox" -> ChapterProvenance.VOX
                            "original" ->
                                ChapterProvenance.ORIGINAL
                            else -> ChapterProvenance.UNKNOWN
                        },
                    )
                engine == "vox" -> return@withContext LoadedChapter(
                    downloaded,
                    provenance = ChapterProvenance.VOX,
                )
                engine == "original" -> {
                    // Saved untranslated (auto-translate was off):
                    // translate it now instead of serving the
                    // original as if that were the setting.
                    val out = AutoTranslator
                        .translateEnToIdResult(
                            downloaded,
                            cacheKey =
                                "${novelId}_ch${chapter.number}",
                            onPartial = onPartial,
                        )
                    return@withContext LoadedChapter(
                        out.text,
                        notice = out.notice,
                        provenance = if (out.complete) {
                            ChapterProvenance.VOX
                        } else {
                            ChapterProvenance.ORIGINAL
                        },
                        translationFailed = !out.complete,
                    )
                }
                else -> {
                    // Legacy download, provenance unrecorded. With
                    // the model present, fetch the source fresh
                    // and translate it for real; only when that
                    // is impossible serve the old copy, labelled.
                    // No model, no fresh attempt: serving the
                    // saved copy must not wait on a doomed fetch.
                    val unavailable = com.literate.novel.data
                        .translate.VoxNexusTranslator.availability()
                    val fresh = if (unavailable == null) {
                        fetchAndTranslate(
                            novelId, chapter, autoTranslate,
                            onPartial
                        )
                    } else {
                        LoadedChapter(
                            null,
                            notice = AutoTranslator.Translated(
                                "", complete = false,
                                status = unavailable,
                            ).notice,
                        )
                    }
                    if (fresh.text != null &&
                        fresh.provenance == ChapterProvenance.VOX
                    ) {
                        return@withContext fresh
                    }
                    return@withContext LoadedChapter(
                        downloaded,
                        notice = "Chapter unduhan lama " +
                            "ditampilkan apa adanya; asal " +
                            "terjemahannya tidak tercatat " +
                            "(bukan jaminan VoxNexus). " +
                            (fresh.notice ?: ""),
                        provenance = ChapterProvenance.UNKNOWN,
                        translationFailed = true,
                    )
                }
            }
        }
        chapter.content?.takeIf { it.isNotBlank() }?.let {
            return@withContext LoadedChapter(it)
        }
        fetchAndTranslate(novelId, chapter, autoTranslate, onPartial)
    }

    /**
     * Parsed chapter-body disk cache (raw source text, before
     * translation, so toggling Auto Translate reuses it and the
     * translation cache stays keyed by source hash). Providers
     * cache raw HTML, but every reopen still re-parsed it and
     * Scribd/uncached providers refetched. Key carries the
     * source URL hash: a catalog shift that renumbers chapters
     * can never serve the previous chapter under a new ordinal.
     * Fresh for the LiterateCache API TTL (24h); on fetch
     * failure the stale entry serves up to its 7d bound, then
     * evicts on read. Adult titles are never cached: the API
     * cache's adult-write block only recognises comic adult
     * keys, so a novel adult body could be written back after
     * a gate-lock purge. Downloads are untouched (separate,
     * user-owned store checked before this path).
     */
    private suspend fun cachedChapterBody(
        novelId: String,
        chapter: ChapterItem,
        extUrl: String,
        fetch: suspend () -> String?
    ): String? {
        val cacheable = !AgeGate.isAdultItem(novelId) &&
            getNovelById(novelId)?.isAdult != true
        val key = "novel_chapter_v1_" + LiterateCache.sha256Hex(
            "$novelId#${chapter.number}#$extUrl"
        )
        if (cacheable) {
            LiterateCache.getCachedApiResponse(key)
                ?.takeIf { it.isNotBlank() }
                ?.let { return it }
        }
        val fresh = fetch()?.takeIf { it.isNotBlank() }
        if (fresh != null) {
            // Cap entry size: the API disk cache has no total
            // trim, one pathological body must not bloat it.
            if (cacheable && fresh.length <= MAX_CACHED_CHAPTER_CHARS) {
                LiterateCache.putCachedApiResponse(key, fresh)
            }
            return fresh
        }
        if (cacheable) {
            return LiterateCache.getCachedApiResponse(
                key, allowExpired = true
            )?.takeIf { it.isNotBlank() }
        }
        return null
    }

    private companion object {
        const val MAX_CACHED_CHAPTER_CHARS = 1024 * 1024
    }

    private suspend fun fetchAndTranslate(
        novelId: String,
        chapter: ChapterItem,
        autoTranslate: Boolean,
        onPartial: ((String) -> Unit)? = null
    ): LoadedChapter {
        val extUrl = chapter.externalUrl?.takeIf { it.isNotBlank() }
            ?: return LoadedChapter(null)
        if (extUrl.startsWith("scribd://")) {
            val body = cachedChapterBody(novelId, chapter, extUrl) {
                withTimeoutOrNull(20000L) {
                    ScribdApi.fetchChapterContent(extUrl)
                }
            }
            if (body.isNullOrBlank()) return LoadedChapter(null)
            if (extUrl.startsWith("scribd://888585392/") &&
                autoTranslate
            ) {
                val out = AutoTranslator.translateEnToIdResult(
                    body,
                    cacheKey =
                        "tr_scribd_v2_${novelId}_ch_${chapter.number}",
                    onPartial = onPartial,
                )
                return LoadedChapter(
                    out.text,
                    notice = out.notice,
                    provenance = if (out.complete) {
                        ChapterProvenance.VOX
                    } else {
                        ChapterProvenance.ORIGINAL
                    },
                    translationFailed = !out.complete,
                )
            }
            return LoadedChapter(body)
        }
        // Route by exact allowlisted host, never by substring:
        // "evil.com/?x=kakuyomu.jp" must not dispatch as
        // Kakuyomu. Unknown hosts (including every removed
        // provider) are not fetched at all.
        val provider = NovelProviders.byHost(extUrl)
        val isSyosetsu =
            isAllowedHost(extUrl, SyosetsuApi.ALLOWED_HOSTS)
        if (provider == null && !isSyosetsu) {
            return LoadedChapter(null)
        }
        val raw = cachedChapterBody(novelId, chapter, extUrl) {
            withTimeoutOrNull(30000L) {
                runCatching {
                    if (isSyosetsu) {
                        SyosetsuApi.fetchChapterContent(extUrl)
                    } else {
                        provider!!.fetchContent(extUrl)
                    }
                }.getOrNull()
            }
        }
        if (raw.isNullOrBlank()) return LoadedChapter(null)
        if (!needsTranslation(novelId, chapter) || !autoTranslate) {
            return LoadedChapter(raw)
        }
        val out = AutoTranslator.translateEnToIdResult(
            raw,
            cacheKey = "${novelId}_ch${chapter.number}",
            onPartial = onPartial,
        )
        return LoadedChapter(
            out.text,
            notice = out.notice,
            provenance = if (out.complete) {
                ChapterProvenance.VOX
            } else {
                ChapterProvenance.ORIGINAL
            },
            translationFailed = !out.complete,
        )
    }

}
