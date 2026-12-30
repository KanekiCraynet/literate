package com.literate.novel.ui.viewmodel

import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.literate.novel.data.AgeGate
import com.literate.novel.data.AutoTranslator
import com.literate.novel.data.ChapterItem
import com.literate.novel.data.DownloadManager
import com.literate.novel.data.LiterateCache
import com.literate.novel.data.Novel
import com.literate.novel.data.NovelRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Fourth screen in the singleton-to-ViewModel migration, following
 * the Notifikasi pilot, Privasi, and Perpustakaan (see
 * docs/architecture.md, "UI state pattern").
 *
 * The ViewModel is the writer of this screen's state and talks to
 * the legacy singletons only through the injected seams; the
 * singleton defaults are a strangler transition, not the target
 * shape.
 *
 * Detail is an AnimatedContent overlay whose view key carries the
 * novel id, and both the outgoing and incoming screens are composed
 * during the transition. A single Activity-scoped ViewModel reset
 * per novel would make the outgoing screen render the incoming
 * novel, so the screen keys this ViewModel per novel id
 * (`viewModel(key = "detail_<novelId>")`) and MainActivity derives
 * the id it passes from the AnimatedContent view key, not from
 * current navigation state: each composition keeps its own novel
 * through the transition and a novel change can never show the
 * previous novel.
 * Keyed instances stay in the Activity store for the session, so
 * [onLeave] cancels collection and resets transient state (dialogs,
 * queries, spoilers) to match the pre-ViewModel remember reset.
 *
 * Chapter loading, bookmark and review edits, and downloads change
 * the underlying data while the screen is visible, so the default
 * [detailChanges] seam bridges the singletons' Compose snapshot
 * state into a Flow and the ViewModel reloads on every change,
 * matching the recomposition the screen relied on pre-ViewModel.
 * Collection is gated to entry/dispose like Perpustakaan: the seam
 * must emit an initial value on collect (snapshotFlow does) and
 * that emission is the entry reload.
 */
data class DetailNovelData(
    val novel: Novel,
    val relatedNovels: List<Novel> = emptyList(),
    val genreLabel: String = "",
    val isLoadingChapters: Boolean = false,
    val chapterLoadError: String? = null,
    val hasMoreChapters: Boolean = false,
    val downloadedChapters: Set<Int> = emptySet(),
    val downloadingChapters: Set<Int> = emptySet()
)

/**
 * Pure derivation of what the screen renders, replicating the
 * pre-ViewModel reads exactly: unknown ids fall back to the first
 * catalogue novel, related novels come from the local catalogue
 * only, and the genre label is normalised, de-duplicated, capped
 * at four.
 */
internal fun buildDetailNovelData(
    requestedId: String,
    novel: Novel?,
    catalogue: List<Novel>,
    normalizeGenre: (String) -> String,
    isLoadingChapters: Boolean,
    chapterLoadError: String? = null,
    hasMoreChapters: Boolean,
    downloadedChapters: Set<Int>,
    downloadingChapters: Set<Int>
): DetailNovelData? {
    val resolved = novel ?: catalogue.firstOrNull() ?: return null
    return DetailNovelData(
        novel = resolved,
        relatedNovels = catalogue.filter { it.id != resolved.id }.take(6),
        genreLabel = resolved.genres.map(normalizeGenre)
            .filter { it.isNotBlank() }.distinct().take(4)
            .joinToString(" · "),
        isLoadingChapters = isLoadingChapters,
        chapterLoadError = chapterLoadError,
        hasMoreChapters = hasMoreChapters,
        downloadedChapters = downloadedChapters,
        downloadingChapters = downloadingChapters
    )
}

/** Chapter search, as before: title or number substring. */
internal fun filterChapters(
    chapters: List<ChapterItem>,
    query: String
): List<ChapterItem> {
    val q = query.trim()
    return if (q.isBlank()) chapters
    else chapters.filter {
        it.title.contains(q, ignoreCase = true) ||
            it.number.toString().contains(q)
    }
}

/** Blank query pages by limit; a search shows at most 40. */
internal fun displayedChapters(
    filtered: List<ChapterItem>,
    query: String,
    limit: Int
): List<ChapterItem> =
    if (query.isBlank()) filtered.take(limit) else filtered.take(40)

/** Resume at saved progress when that chapter exists, else first. */
internal fun resumeChapterNumber(novel: Novel): Int {
    val saved = novel.readingProgress?.currentChapter
    return if (saved != null &&
        novel.chaptersList.any { it.number == saved }
    ) {
        saved
    } else {
        novel.chaptersList.firstOrNull()?.number ?: 1
    }
}

private val foreignScript =
    Regex("""[\u3040-\u30FF\u4E00-\u9FFF\uAC00-\uD7AF]""")
private val englishWords = Regex(
    """\b(the|and|with|his|her|into|world|after|that|from)\b""",
    RegexOption.IGNORE_CASE
)

/** Synopsis translation trigger, unchanged from the screen. */
internal fun needsSynopsisTranslation(novel: Novel): Boolean {
    val raw = novel.synopsis.trim()
    val hasForeign = raw.contains(foreignScript)
    val looksEn = !hasForeign &&
        (novel.originalLanguage.contains("EN", ignoreCase = true) ||
            englishWords.findAll(raw).count() >= 3)
    return raw.isNotBlank() && (hasForeign || looksEn)
}

/** Initial synopsis text before any translation lands. */
internal fun initialDisplaySynopsis(
    novel: Novel,
    cachedTranslation: String?
): String = when {
    !cachedTranslation.isNullOrBlank() -> cachedTranslation
    novel.synopsis.isBlank() ||
        novel.synopsis.startsWith("Light Novel lengkap") ->
        "Memuat sinopsis..."
    needsSynopsisTranslation(novel) -> "Memuat sinopsis..."
    else -> novel.synopsis
}

private val whitespaceRun = Regex("""\s+""")

/** Collapse every whitespace run to one space, for comparison. */
internal fun normalizeWhitespace(text: String): String =
    text.replace(whitespaceRun, " ").trim()

/** One-shot message for the composable to show and clear. */
data class DetailMessage(val id: Long, val text: String)

data class DetailNovelUiState(
    val data: DetailNovelData? = null,
    val displaySynopsis: String = "",
    // Set when the synopsis on screen is the untranslated
    // original because VoxNexus is unavailable/failed.
    val synopsisNotice: String? = null,
    val isSynopsisExpanded: Boolean = false,
    val isSynopsisOverflowing: Boolean = false,
    val showAllChaptersDialog: Boolean = false,
    val showAllReviewsDialog: Boolean = false,
    val revealedSpoilers: Set<String> = emptySet(),
    val inlineChapterQuery: String = "",
    val inlineChapterLimit: Int = 20,
    val dialogChapterQuery: String = "",
    val dialogChapterLimit: Int = 20,
    val message: DetailMessage? = null
)

class DetailNovelViewModel(
    private val novelId: String,
    private val loadDetail: (String) -> DetailNovelData? = { id ->
        val novel = NovelRepository.getNovelById(id)
        val resolved = novel ?: NovelRepository.novels.firstOrNull()
        buildDetailNovelData(
            requestedId = id,
            novel = novel,
            catalogue = NovelRepository.novels,
            normalizeGenre = NovelRepository::normalizeGenreLabel,
            isLoadingChapters = resolved?.let {
                NovelRepository.isLoadingChaptersFor(it.id)
            } == true,
            chapterLoadError = resolved?.let {
                NovelRepository.chapterLoadErrorFor(it.id)
            },
            hasMoreChapters = resolved?.let {
                NovelRepository.hasMoreChapters(it.id)
            } == true,
            downloadedChapters = resolved?.chaptersList.orEmpty()
                .filter {
                    DownloadManager.isNovelChapterDownloaded(
                        resolved!!.id, it.number, it.externalUrl
                    )
                }.map { it.number }.toSet(),
            downloadingChapters = resolved?.chaptersList.orEmpty()
                .filter {
                    DownloadManager.isNovelChapterDownloading(
                        resolved!!.id, it.number
                    )
                }.map { it.number }.toSet()
        )
    },
    private val loadChapters:
        suspend (String, Boolean) -> Boolean =
        { id, nextPage ->
            NovelRepository.loadChaptersIfNeeded(id, nextPage)
        },
    private val toggleReviewHelpful: (String, String) -> Unit =
        { id, reviewId ->
            NovelRepository.toggleReviewHelpful(id, reviewId)
        },
    private val downloadChapter:
        suspend (String, ChapterItem) -> Boolean =
        { id, chapter ->
            DownloadManager.downloadNovelChapter(id, chapter)
        },
    private val cancelDownload: (String, Int) -> Unit =
        { id, chapterNumber ->
            DownloadManager.cancelNovelDownload(id, chapterNumber)
        },
    // Only the VoxNexus cache key: the legacy tr_id_v5_syn_
    // entries may hold removed fallback-engine translations
    // and are never read again. The key is bound to the exact
    // synopsis text, matching AutoTranslator's write key.
    private val cachedSynopsisTranslation: (Novel) -> String? =
        { novel ->
            LiterateCache.getValidatedApiResponse(
                "tr_id_v7_vox_syn_${novel.id}_" +
                    LiterateCache.sha256Hex(
                        novel.synopsis.trim()
                    ),
                allowExpired = true
            ) { com.literate.novel.data.ProviderPayload.isText(it) }
        },
    private val translateSynopsis:
        suspend (String, String) -> AutoTranslator.Translated =
        { text, cacheKey ->
            AutoTranslator.translateEnToIdResult(
                text, cacheKey = cacheKey
            )
        },
    private val detailChanges: (String) -> Flow<Unit> = { id ->
        snapshotFlow {
            listOf(
                NovelRepository.novels,
                NovelRepository.remoteNovels,
                NovelRepository.isLoadingChaptersFor(id),
                NovelRepository.chapterLoadErrorFor(id),
                NovelRepository.hasMoreChapters(id),
                DownloadManager.downloadedNovelChapters.toMap(),
                DownloadManager.activeDownloads.toMap(),
                // Unlock/lock while detail stays open must
                // reload chapters (gate error clears / appears).
                AgeGate.gateVersion
            )
        }.map { }
    }
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        loadDetail(novelId).let { initial ->
            DetailNovelUiState(
                data = initial,
                displaySynopsis = initial?.let {
                    initialDisplaySynopsis(
                        it.novel,
                        cachedSynopsisTranslation(it.novel)
                    )
                } ?: ""
            )
        }
    )
    val uiState: StateFlow<DetailNovelUiState> = _uiState.asStateFlow()

    private var changesJob: Job? = null
    private var chaptersRequested = false
    private var seenGateVersion = AgeGate.gateVersion
    private var synopsisKey: String? = null
    private var synopsisTranslatedKey: String? = null
    private var synopsisFailedKey: String? = null
    private var synopsisTranslatingKey: String? = null
    private var synopsisJob: Job? = null
    // Bumped on leave and on each launch: a cancelled attempt
    // that ignores cancellation must not clear the next
    // attempt's guard or overwrite its result.
    private var synopsisGeneration = 0
    private var synopsisVisible = false
    private var isActive = false
    private var messageCounter = 0L

    /**
     * Entry: start collecting changes; the seam's initial emission
     * is the entry reload, so no change can fall between an
     * explicit reload and subscription actually starting. Chapter
     * loading is requested once per visit, as the pre-ViewModel
     * LaunchedEffect did, and only once a novel resolves.
     */
    fun onEntry() {
        isActive = true
        // A message posted after the previous visit left must not
        // surface as if it just happened.
        _uiState.update { it.copy(message = null) }
        changesJob?.cancel()
        changesJob = viewModelScope.launch {
            detailChanges(novelId).collect { reload() }
        }
    }

    /** Dispose: stop collecting, reset transient state. */
    fun onLeave() {
        isActive = false
        synopsisVisible = false
        // Cancel an in-flight translation: this keyed ViewModel
        // outlives the visit, so an attempt left running would
        // block the next visit's visibility from retrying, and
        // its late failure would land with no retry until the
        // item recomposed. The pre-ViewModel effect died with
        // the composition and retried on the next visit.
        cancelSynopsisTranslation()
        changesJob?.cancel()
        changesJob = null
        chaptersRequested = false
        _uiState.update { state ->
            state.copy(
                isSynopsisExpanded = false,
                isSynopsisOverflowing = false,
                showAllChaptersDialog = false,
                showAllReviewsDialog = false,
                revealedSpoilers = emptySet(),
                inlineChapterQuery = "",
                inlineChapterLimit = 20,
                dialogChapterQuery = "",
                dialogChapterLimit = 20,
                message = null
            )
        }
    }

    fun onSynopsisExpandedToggle() = _uiState.update {
        it.copy(isSynopsisExpanded = !it.isSynopsisExpanded)
    }

    fun onSynopsisOverflowChange(overflowing: Boolean) {
        // Guarded: text layout reports on every recomposition, and
        // an unguarded write would loop state -> layout -> state.
        _uiState.update { state ->
            if (state.isSynopsisExpanded ||
                state.isSynopsisOverflowing == overflowing
            ) {
                state
            } else {
                state.copy(isSynopsisOverflowing = overflowing)
            }
        }
    }

    fun onAllChaptersDialogShown() = _uiState.update {
        it.copy(showAllChaptersDialog = true)
    }

    fun onAllChaptersDialogDismissed() = _uiState.update {
        it.copy(showAllChaptersDialog = false)
    }

    fun onAllReviewsDialogShown() = _uiState.update {
        it.copy(showAllReviewsDialog = true)
    }

    fun onAllReviewsDialogDismissed() = _uiState.update {
        it.copy(showAllReviewsDialog = false)
    }

    fun onInlineChapterQueryChange(query: String) =
        _uiState.update { it.copy(inlineChapterQuery = query) }

    fun onInlineChapterLimitIncrease() = _uiState.update {
        it.copy(inlineChapterLimit = it.inlineChapterLimit + 20)
    }

    fun onDialogChapterQueryChange(query: String) =
        _uiState.update { it.copy(dialogChapterQuery = query) }

    fun onDialogChapterLimitIncrease() = _uiState.update {
        it.copy(dialogChapterLimit = it.dialogChapterLimit + 20)
    }

    /**
     * Retry a failed chapter-list load in place. The result
     * lands through [detailChanges] (novels/loading/error
     * snapshot state), so the open page updates without the
     * user leaving and re-entering.
     */
    fun onRetryChapters() {
        val id = _uiState.value.data?.novel?.id ?: return
        viewModelScope.launch { loadChapters(id, false) }
    }

    /** Next chapter page from the source, as before. */
    fun onLoadNextChapterPage() {
        val id = _uiState.value.data?.novel?.id ?: return
        viewModelScope.launch { loadChapters(id, true) }
    }

    /**
     * Download one chapter in the background (WorkManager); tapping
     * again while it downloads cancels it. Result is a one-shot
     * message; completion itself lands via the downloaded set.
     */
    fun onDownloadChapter(chapter: ChapterItem) {
        val data = _uiState.value.data ?: return
        if (chapter.number in data.downloadingChapters) {
            cancelDownload(data.novel.id, chapter.number)
            postMessage("Download ${chapter.title} dibatalkan")
            reload()
            return
        }
        if (chapter.number in data.downloadedChapters) {
            return
        }
        val id = data.novel.id
        viewModelScope.launch {
            val ok = downloadChapter(id, chapter)
            // Finishing after dispose must not post a message that
            // surfaces stale on the next visit; pre-ViewModel the
            // composition scope died with the screen.
            if (isActive) {
                postMessage(
                    if (ok) {
                        "Download ${chapter.title} dimulai di latar belakang"
                    } else {
                        "Gagal memulai download ${chapter.title}"
                    }
                )
                reload()
            }
        }
    }

    /** Clear only the message that was shown, by id. */
    fun onMessageShown(id: Long) = _uiState.update { state ->
        if (state.message?.id == id) {
            state.copy(message = null)
        } else {
            state
        }
    }

    private fun postMessage(text: String) {
        if (!isActive) return
        messageCounter++
        _uiState.update {
            it.copy(message = DetailMessage(messageCounter, text))
        }
    }

    /**
     * Review tap: a hidden spoiler is revealed; a visible review
     * is marked helpful, as before.
     */
    fun onReviewClick(reviewId: String, isSpoiler: Boolean) {
        val state = _uiState.value
        val novel = state.data?.novel ?: return
        if (isSpoiler && reviewId !in state.revealedSpoilers) {
            _uiState.update {
                it.copy(
                    revealedSpoilers = it.revealedSpoilers + reviewId
                )
            }
        } else {
            toggleReviewHelpful(novel.id, reviewId)
            postMessage("Ditandai membantu")
            reload()
        }
    }

    private fun reload() {
        if (AgeGate.gateVersion != seenGateVersion) {
            seenGateVersion = AgeGate.gateVersion
            chaptersRequested = false
        }
        val loaded = loadDetail(novelId)
        val hadNovel = _uiState.value.data != null
        _uiState.update { it.copy(data = loaded) }
        if (loaded != null) {
            if (!chaptersRequested) {
                chaptersRequested = true
                viewModelScope.launch {
                    loadChapters(novelId, false)
                }
            }
            refreshSynopsis()
        } else if (hadNovel) {
            cancelSynopsisTranslation()
            synopsisKey = null
            synopsisTranslatedKey = null
            synopsisFailedKey = null
        }
    }

    /**
     * The synopsis item composed (the user scrolled to it), as the
     * pre-ViewModel LaunchedEffect inside the LazyColumn item did.
     * Only then is translation worth its network/ML Kit cost, and
     * a previous failure is retried on this fresh visibility.
     */
    fun onSynopsisVisible() {
        synopsisVisible = true
        synopsisFailedKey = null
        refreshSynopsis()
    }

    private fun cancelSynopsisTranslation() {
        synopsisGeneration++
        synopsisJob?.cancel()
        synopsisJob = null
        synopsisTranslatingKey = null
    }

    /**
     * Synopsis display follows the resolved novel. Translation is
     * launched once per (novel, synopsis) pair, and only while the
     * synopsis is visible, so catalogue reloads do not re-translate
     * or flash the loading text. A failed result falls back to
     * the raw text and is retried on the next visibility, not on
     * every reload. Failure is blank, an exception, or a result
     * identical to the raw synopsis: the production translator
     * falls back to the original chunks on total failure instead
     * of returning blank. A partial failure (some chunks raw,
     * some translated) is not detected this way and is not
     * retried.
     */
    private fun refreshSynopsis() {
        val novel = _uiState.value.data?.novel ?: return
        val key = "${novel.id}\n${novel.synopsis}"
        if (key != synopsisKey) {
            // Cancel before the guards below: a new synopsis
            // that needs no translation launches nothing, but
            // the old attempt must still stop, or its late
            // finish writes the per-novel cache and the next
            // visit shows the old synopsis's translation.
            cancelSynopsisTranslation()
            synopsisKey = key
            _uiState.update {
                it.copy(
                    displaySynopsis = initialDisplaySynopsis(
                        novel, cachedSynopsisTranslation(novel)
                    ),
                    synopsisNotice = null,
                    isSynopsisOverflowing = false
                )
            }
        }
        if (!synopsisVisible || !needsSynopsisTranslation(novel) ||
            key == synopsisTranslatedKey ||
            key == synopsisFailedKey ||
            key == synopsisTranslatingKey
        ) {
            return
        }
        synopsisTranslatingKey = key
        val generation = ++synopsisGeneration
        val raw = novel.synopsis.trim()
        synopsisJob = viewModelScope.launch {
            val result = try {
                translateSynopsis(raw, "syn_${novel.id}")
            } catch (e: CancellationException) {
                if (generation == synopsisGeneration &&
                    synopsisTranslatingKey == key
                ) {
                    synopsisTranslatingKey = null
                }
                throw e
            } catch (e: Exception) {
                null
            }
            // A superseded attempt (cancelled on leave but the
            // translator ignored cancellation) must not clear
            // the next attempt's guard or overwrite its result.
            if (generation != synopsisGeneration) return@launch
            if (synopsisTranslatingKey == key) {
                synopsisTranslatingKey = null
            }
            // Drop the result if the novel moved on meanwhile.
            if (synopsisKey != key) return@launch
            // Whitespace-normalised: total failure on a
            // multi-paragraph synopsis returns the raw chunks
            // rejoined, which differs from the raw text only in
            // whitespace (CRLF, blank-line runs, inner spacing).
            val translated = result?.text?.trim()
            val failed = result?.complete != true ||
                translated.isNullOrBlank() ||
                normalizeWhitespace(translated) ==
                normalizeWhitespace(raw)
            if (failed) {
                synopsisFailedKey = key
            } else {
                synopsisTranslatedKey = key
            }
            _uiState.update { state ->
                state.copy(
                    // A failed result keeps a cached translation
                    // already on screen; only the loading text
                    // falls back to the raw synopsis.
                    displaySynopsis = if (failed) {
                        if (state.displaySynopsis ==
                            "Memuat sinopsis..."
                        ) {
                            novel.synopsis
                        } else {
                            state.displaySynopsis
                        }
                    } else {
                        translated
                    },
                    // Notice only when the raw synopsis is
                    // actually what shows (loading text about
                    // to fall back, or raw already shown by a
                    // previous failure being retried): a kept
                    // cached translation must not be labelled
                    // as the original.
                    synopsisNotice = if (
                        failed && (
                            state.displaySynopsis ==
                                "Memuat sinopsis..." ||
                                normalizeWhitespace(
                                    state.displaySynopsis
                                ) == normalizeWhitespace(raw)
                            )
                    ) {
                        result?.notice
                            ?: "Terjemahan VoxNexus gagal — " +
                                "sinopsis asli ditampilkan."
                    } else {
                        null
                    }
                )
            }
        }
    }
}
