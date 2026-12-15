package com.literate.novel.ui.viewmodel

import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.literate.novel.data.AutoTranslator
import com.literate.novel.data.ChapterItem
import com.literate.novel.data.DownloadManager
import com.literate.novel.data.LiterateCache
import com.literate.novel.data.Novel
import com.literate.novel.data.NovelRepository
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
 * (`viewModel(key = "detail_<novelId>")`): each novel gets its own
 * state and a novel change can never show the previous novel.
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

/** One-shot message for the composable to show and clear. */
data class DetailMessage(val id: Long, val text: String)

data class DetailNovelUiState(
    val data: DetailNovelData? = null,
    val displaySynopsis: String = "",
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
            hasMoreChapters = resolved?.let {
                NovelRepository.hasMoreChapters(it.id)
            } == true,
            downloadedChapters = resolved?.chaptersList.orEmpty()
                .filter {
                    DownloadManager.isNovelChapterDownloaded(
                        resolved!!.id, it.number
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
            NovelRepository.loadSakuraChaptersIfNeeded(id, nextPage)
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
    private val cachedSynopsisTranslation: (String) -> String? =
        { id ->
            LiterateCache.getCachedApiResponse(
                "tr_id_v5_syn_$id", allowExpired = true
            )
        },
    private val translateSynopsis:
        suspend (String, String) -> String =
        { text, cacheKey ->
            AutoTranslator.translateEnToId(text, cacheKey = cacheKey)
        },
    private val detailChanges: (String) -> Flow<Unit> = { id ->
        snapshotFlow {
            listOf(
                NovelRepository.novels,
                NovelRepository.remoteNovels,
                NovelRepository.isLoadingChaptersFor(id),
                NovelRepository.hasMoreChapters(id),
                DownloadManager.downloadedNovelChapters.toMap(),
                DownloadManager.activeDownloads.toMap()
            )
        }.map { }
    }
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        DetailNovelUiState(data = loadDetail(novelId))
    )
    val uiState: StateFlow<DetailNovelUiState> = _uiState.asStateFlow()

    private var changesJob: Job? = null
    private var chaptersRequested = false
    private var synopsisKey: String? = null
    private var messageCounter = 0L

    init {
        refreshSynopsis()
    }

    /**
     * Entry: start collecting changes; the seam's initial emission
     * is the entry reload, so no change can fall between an
     * explicit reload and subscription actually starting. Chapter
     * loading is requested once per visit, as the pre-ViewModel
     * LaunchedEffect did, and only once a novel resolves.
     */
    fun onEntry() {
        changesJob?.cancel()
        changesJob = viewModelScope.launch {
            detailChanges(novelId).collect { reload() }
        }
    }

    /** Dispose: stop collecting, reset transient state. */
    fun onLeave() {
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

    /** Next chapter page from the source, as before. */
    fun onLoadNextChapterPage() {
        val id = _uiState.value.data?.novel?.id ?: return
        viewModelScope.launch { loadChapters(id, true) }
    }

    /** Download one chapter; result is a one-shot message. */
    fun onDownloadChapter(chapter: ChapterItem) {
        val data = _uiState.value.data ?: return
        if (chapter.number in data.downloadedChapters ||
            chapter.number in data.downloadingChapters
        ) {
            return
        }
        val id = data.novel.id
        viewModelScope.launch {
            val ok = downloadChapter(id, chapter)
            messageCounter++
            _uiState.update {
                it.copy(
                    message = DetailMessage(
                        id = messageCounter,
                        text = if (ok) {
                            "${chapter.title} berhasil diunduh!"
                        } else {
                            "Gagal mengunduh ${chapter.title}"
                        }
                    )
                )
            }
            reload()
        }
    }

    fun onMessageShown() =
        _uiState.update { it.copy(message = null) }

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
            messageCounter++
            _uiState.update {
                it.copy(
                    message = DetailMessage(
                        messageCounter, "Ditandai membantu"
                    )
                )
            }
            reload()
        }
    }

    private fun reload() {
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
            synopsisKey = null
        }
    }

    /**
     * Synopsis display follows the resolved novel. Translation is
     * launched once per (novel, synopsis) pair so catalogue reloads
     * do not re-translate or flash the loading text.
     */
    private fun refreshSynopsis() {
        val novel = _uiState.value.data?.novel ?: return
        val key = "${novel.id}\n${novel.synopsis}"
        if (key == synopsisKey) return
        synopsisKey = key
        _uiState.update {
            it.copy(
                displaySynopsis = initialDisplaySynopsis(
                    novel, cachedSynopsisTranslation(novel.id)
                ),
                isSynopsisOverflowing = false
            )
        }
        if (needsSynopsisTranslation(novel)) {
            viewModelScope.launch {
                val translated = translateSynopsis(
                    novel.synopsis.trim(), "syn_${novel.id}"
                ).trim()
                // Drop the result if the novel moved on meanwhile.
                if (synopsisKey == key) {
                    _uiState.update {
                        it.copy(
                            displaySynopsis = translated.ifBlank {
                                novel.synopsis
                            }
                        )
                    }
                }
            }
        }
    }
}
