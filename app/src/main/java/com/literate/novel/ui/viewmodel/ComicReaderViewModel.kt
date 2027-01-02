package com.literate.novel.ui.viewmodel

import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.literate.novel.data.AppSettings
import com.literate.novel.data.ComicChapter
import com.literate.novel.data.ComicItem
import com.literate.novel.data.ComicRepository
import com.literate.novel.data.DownloadManager
import com.literate.novel.data.GuestStorage
import com.literate.novel.data.KeiyoushiComicApi
import com.literate.novel.data.NovelRepository
import com.literate.novel.data.ReaderScrollPosition
import com.literate.novel.data.SearchAliasHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import com.literate.novel.core.AppLog

/**
 * Comic reader in the singleton-to-ViewModel migration, following
 * Reader (see docs/architecture.md, "UI state pattern").
 *
 * Keyed per (comic, initial chapter, position flag) like Reader:
 * a different target gets its own instance, chapter changes inside
 * one visit stay in this instance, [onEntry] resets to the entry
 * target and [onLeave] cancels every job, matching the
 * pre-ViewModel remember reset on re-entry. Scroll state, zoom/pan
 * gestures, keep-screen-on and system bars stay in the composable;
 * only their results (visible indices, scroll offsets) arrive as
 * events. The saved scroll position stays out of UiState so
 * debounced scroll saves do not recompose the reader.
 *
 * The catalogue entry, app settings and download state change
 * while the screen is visible, so the default [readerChanges]
 * seam bridges the singletons' snapshot state into a Flow; the
 * initial emission is the entry reload. Every asynchronous writer
 * (chapter load, auto-append) carries a generation guard bumped
 * on chapter change, retry and leave, so a superseded attempt
 * that ignores cancellation cannot overwrite the current chapter.
 */

/** One row of the continuous comic stream: a chapter bridge or a page. */
sealed class ComicStreamEntry(
    val chapterNumber: Int,
    val chapterTitle: String
) {
    class Bridge(chapterNumber: Int, chapterTitle: String) :
        ComicStreamEntry(chapterNumber, chapterTitle)

    class Page(
        chapterNumber: Int,
        chapterTitle: String,
        val url: String,
        val pageIdx: Int
    ) : ComicStreamEntry(chapterNumber, chapterTitle)
}

data class ComicReaderData(
    val comic: ComicItem?,
    val appSettings: AppSettings = AppSettings(),
    val downloadedChapterPaths: Set<String> = emptySet(),
    val downloadingChapterPaths: Set<String> = emptySet()
)

data class ComicReaderUiState(
    val data: ComicReaderData,
    val currentChapterNumber: Int,
    val streamEntries: List<ComicStreamEntry> = emptyList(),
    val loadedChapterNumbers: Set<Int> = emptySet(),
    val isAppendingNext: Boolean = false,
    val isLoadingPages: Boolean = true,
    val loadError: Boolean = false,
    val isFullscreen: Boolean = true,
    val showChapterListDialog: Boolean = false
)

/**
 * Pure progress fraction for the active chapter, extracted from
 * composition so it is unit-testable: 0 at the chapter start, 1
 * once the chapter bottom is reached, linear in between.
 */
internal fun comicProgressFraction(
    entries: List<ComicStreamEntry>,
    activeChapterNumber: Int,
    firstVisibleIndex: Int,
    firstVisibleScrollOffset: Int,
    lastVisibleIndex: Int,
    totalItemsCount: Int,
    firstVisibleItemSize: Int = 0,
    lastVisibleItemBottom: Int = 0,
    viewportEndOffset: Int = 0
): Float {
    if (totalItemsCount <= 0 || entries.isEmpty()) return 0f
    val chStart = entries.indexOfFirst {
        it.chapterNumber == activeChapterNumber
    }.coerceAtLeast(0)
    val chEnd = entries.indexOfLast {
        it.chapterNumber == activeChapterNumber
    }.coerceAtLeast(chStart)
    val chSpan = (chEnd - chStart).coerceAtLeast(1)
    // Scrolling inside one tall page keeps firstVisibleIndex at
    // the chapter start; the offset within that page is the
    // progress (QA 30 Dec 2026: still 0% after scrolling page 1).
    val withinItem = if (firstVisibleItemSize > 0) {
        (firstVisibleScrollOffset.toFloat() / firstVisibleItemSize.toFloat())
            .coerceIn(0f, 1f)
    } else 0f
    // Bottom reached: last row visible and fully inside the
    // viewport after some scroll. Last-row-visible alone would
    // report 100% at open for a chapter that fits one screen.
    val scrolled = firstVisibleIndex > chStart ||
        firstVisibleScrollOffset > 0
    // A visible row past the active chapter (auto-appended next
    // chapter) proves its bottom was reached, whatever that
    // later row's geometry is (PR #145 review).
    val atBottom = scrolled && (lastVisibleIndex > chEnd ||
        (lastVisibleIndex >= chEnd &&
            viewportEndOffset > 0 &&
            lastVisibleItemBottom in 1..viewportEndOffset))
    if (atBottom) return 1f
    return ((firstVisibleIndex - chStart + withinItem) / chSpan.toFloat())
        .coerceIn(0f, 1f)
}

class ComicReaderViewModel(
    private val comicId: String,
    private val initialChapterNumber: Int,
    private val initialChapterIsPosition: Boolean = false,
    private val initialChapterPath: String = "",
    private val readerChanges: Flow<ComicReaderData> = snapshotFlow {
        // No catalogue fallback: an unknown/not-yet-loaded id
        // stays in the loading/error state instead of showing
        // and saving progress against an unrelated comic.
        val comic = ComicRepository.getComicById(comicId)
        ComicReaderData(
            comic = comic,
            appSettings = NovelRepository.appSettings,
            downloadedChapterPaths = comic?.chapters.orEmpty()
                .filter { DownloadManager.isComicChapterDownloaded(comicId, it.path) }
                .map { it.path }.toSet(),
            downloadingChapterPaths = comic?.chapters.orEmpty()
                .filter { DownloadManager.isComicChapterDownloading(comicId, it.path) }
                .map { it.path }.toSet()
        )
    },
    private val loadDetail: suspend (String) -> ComicItem? =
        { ComicRepository.loadDetailIfNeeded(it) },
    private val getComic: (String) -> ComicItem? =
        { ComicRepository.getComicById(it) },
    private val resolveChapter: (List<ComicChapter>, Int) -> ComicChapter? =
        { chapters, number -> ComicRepository.resolveComicChapter(chapters, number) },
    private val resolveResume: (List<ComicChapter>, Int) -> ComicChapter? =
        { chapters, position ->
            ComicRepository.resolveResumeChapter(chapters, position, isPosition = true)
        },
    private val fetchPages: suspend (comicTitle: String, chapter: ComicChapter) -> List<String> =
        { title, chapter -> fetchComicChapterPages(comicId, title, chapter) },
    private val loadSavedScroll: (String) -> ReaderScrollPosition? =
        { GuestStorage.loadComicScrollPosition(it) },
    private val saveScroll: (String, ReaderScrollPosition) -> Unit =
        { id, position -> GuestStorage.saveComicScrollPosition(id, position) },
    private val saveProgress: (
        comic: ComicItem, chapter: Int, total: Int, finished: Boolean
    ) -> Unit = { comic, chapter, total, finished ->
        ComicRepository.updateComicReadingProgress(comic, chapter, total, finished)
    },
    private val downloadChapter: suspend (ComicChapter) -> Unit =
        { DownloadManager.downloadComicChapter(comicId, it) },
    private val cancelDownload: (ComicChapter) -> Unit =
        { DownloadManager.cancelComicDownload(comicId, it.path) }
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        ComicReaderUiState(
            data = ComicReaderData(comic = null),
            currentChapterNumber = initialChapterNumber.coerceAtLeast(1)
        )
    )
    val uiState: StateFlow<ComicReaderUiState> = _uiState.asStateFlow()

    private var generation = 0
    private var active = false
    private var collectJob: Job? = null
    private var loadJob: Job? = null
    private var appendJob: Job? = null
    // Consumed by the first chapter load; later navigation sets
    // currentChapterNumber to real identities.
    private var resumePosition = 0
    // Stored chapter path for resume, consumed like
    // resumePosition: it wins over identity/position when a
    // provider refresh renumbered chapters.
    private var resumePath = ""

    private var fullscreenTouched = false

    fun onEntry() {
        active = true
        fullscreenTouched = false
        generation++
        resumePosition = if (initialChapterIsPosition) {
            initialChapterNumber.coerceAtLeast(1)
        } else 0
        resumePath = initialChapterPath
        _uiState.value = ComicReaderUiState(
            data = _uiState.value.data,
            currentChapterNumber = initialChapterNumber.coerceAtLeast(1),
            isFullscreen = _uiState.value.data.appSettings.fullscreenReader
        )
        collectJob?.cancel()
        collectJob = viewModelScope.launch {
            readerChanges.collect { data ->
                if (!active) return@collect
                _uiState.update { state ->
                    state.copy(
                        data = data,
                        // Fullscreen default follows the setting
                        // until the user toggles it this visit.
                        isFullscreen = if (fullscreenTouched) {
                            state.isFullscreen
                        } else data.appSettings.fullscreenReader
                    )
                }
            }
        }
        loadChapter()
    }

    fun onLeave() {
        active = false
        generation++
        collectJob?.cancel()
        loadJob?.cancel()
        appendJob?.cancel()
    }

    fun onToggleFullscreen() =
        onFullscreenChange(!_uiState.value.isFullscreen)

    fun onFullscreenChange(fullscreen: Boolean) {
        fullscreenTouched = true
        _uiState.update { it.copy(isFullscreen = fullscreen) }
    }

    fun onChapterListShown() =
        _uiState.update { it.copy(showChapterListDialog = true) }

    fun onChapterListDismissed() =
        _uiState.update { it.copy(showChapterListDialog = false) }

    fun onChapterSelected(number: Int) {
        // Explicit selection wins over a resume position left
        // set by a failed positional entry load.
        resumePosition = 0
        resumePath = ""

        _uiState.update {
            it.copy(currentChapterNumber = number, showChapterListDialog = false)
        }
        loadChapter()
    }

    fun onRetry() = loadChapter()

    fun onDownloadToggle(chapter: ComicChapter) {
        val data = _uiState.value.data
        when {
            chapter.path in data.downloadingChapterPaths -> cancelDownload(chapter)
            chapter.path !in data.downloadedChapterPaths ->
                viewModelScope.launch { downloadChapter(chapter) }
        }
    }

    fun savedScrollPosition(): ReaderScrollPosition? = loadSavedScroll(comicId)

    /**
     * Persist scroll + reading progress for the visible position.
     * The composable supplies list indices; the chapter-relative
     * maths (last-by-position, never by provider number) lives
     * here so it is unit-testable.
     */
    fun onSaveProgress(
        activeChapterNumber: Int,
        firstVisibleIndex: Int,
        firstVisibleScrollOffset: Int,
        lastVisibleIndex: Int
    ) {
        val state = _uiState.value
        val comic = state.data.comic ?: return
        val entries = state.streamEntries
        // Nothing loaded for this chapter yet: saving now would
        // persist a bogus position and, on the last chapter, a
        // premature finished flag.
        if (entries.none { it.chapterNumber == activeChapterNumber }) return
        val activeStart = entries.indexOfFirst {
            it.chapterNumber == activeChapterNumber
        }.coerceAtLeast(0)
        saveScroll(
            comicId,
            ReaderScrollPosition(
                chapterNumber = activeChapterNumber,
                itemIndex = (firstVisibleIndex - activeStart).coerceAtLeast(0),
                scrollOffset = firstVisibleScrollOffset
            )
        )
        val chapters = comic.chapters
        val activeIndex = chapters.indexOfFirst {
            it.number == activeChapterNumber
        }.let { if (it >= 0) it else 0 }
        val isLastAndFinished = activeIndex >= chapters.lastIndex &&
            lastVisibleIndex >= entries.indexOfLast {
                it.chapterNumber == activeChapterNumber
            }.coerceAtLeast(0)
        saveProgress(
            comic,
            activeChapterNumber,
            chapters.size.coerceAtLeast(1),
            isLastAndFinished
        )
    }

    /** Last chapter fully read: mark finished (progress bar at 100%). */
    fun onMarkFinished(activeChapterNumber: Int) {
        val comic = _uiState.value.data.comic ?: return
        saveProgress(
            comic,
            activeChapterNumber,
            comic.chapters.size.coerceAtLeast(1),
            true
        )
    }

    /** Auto-append the next chapter when the stream nears its end. */
    fun onLastVisibleChanged(lastVisibleIndex: Int) {
        val state = _uiState.value
        if (state.isAppendingNext || state.isLoadingPages) return
        val entries = state.streamEntries
        if (entries.isEmpty() || lastVisibleIndex < entries.size - 3) return
        val chapters = state.data.comic?.chapters.orEmpty()
        val lastChNum = entries.lastOrNull()?.chapterNumber ?: return
        val lastChIdx = chapters.indexOfFirst { it.number == lastChNum }
        val nextCh = if (lastChIdx >= 0) chapters.getOrNull(lastChIdx + 1) else null
        if (nextCh == null || nextCh.number in state.loadedChapterNumbers) return
        val gen = generation
        val title = state.data.comic?.title.orEmpty()
        _uiState.update { it.copy(isAppendingNext = true) }
        appendJob = viewModelScope.launch {
            try {
                val pages = fetchPages(title, nextCh)
                if (!active || gen != generation) return@launch
                if (pages.isNotEmpty()) {
                    val appended = buildList {
                        add(ComicStreamEntry.Bridge(nextCh.number, nextCh.title))
                        pages.forEachIndexed { idx, url ->
                            add(ComicStreamEntry.Page(nextCh.number, nextCh.title, url, idx))
                        }
                    }
                    _uiState.update {
                        it.copy(
                            streamEntries = it.streamEntries + appended,
                            loadedChapterNumbers = it.loadedChapterNumbers + nextCh.number
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.swallowed("ComicReaderViewModel", e)
            } finally {
                if (active && gen == generation) {
                _uiState.update { it.copy(isAppendingNext = false) }
            }
            }
        }
    }

    private fun loadChapter() {
        val gen = ++generation
        appendJob?.cancel()
        _uiState.update {
            it.copy(
                isLoadingPages = true,
                loadError = false,
                streamEntries = emptyList(),
                loadedChapterNumbers = emptySet(),
                isAppendingNext = false
            )
        }
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            try {
                var latest = getComic(comicId)
                if (latest == null || latest.chapters.isEmpty()) {
                    latest = loadDetail(comicId)
                }
                val chList = latest?.chapters.orEmpty()
                val target = chList.firstOrNull {
                    resumePath.isNotBlank() && it.path == resumePath
                } ?: if (resumePosition > 0) {
                    // Consume only after a successful fetch
                    // below: a failed load must retry
                    // positionally, not identity-first.
                    resolveResume(chList, resumePosition)
                } else {
                    resolveChapter(chList, _uiState.value.currentChapterNumber)
                }
                if (target == null) {
                    if (active && gen == generation) {
                        _uiState.update { it.copy(loadError = true) }
                    }
                    return@launch
                }
                val title = latest?.title
                    ?: _uiState.value.data.comic?.title.orEmpty()
                val pages = fetchPages(title, target)
                if (!active || gen != generation) return@launch
                if (pages.isNotEmpty()) {
                    resumePosition = 0
                    resumePath = ""

                    _uiState.update {
                        it.copy(
                            // State holds the resolved identity,
                            // not the entry position, so saved
                            // scroll matching and retry target
                            // the chapter actually shown.
                            currentChapterNumber = target.number,
                            streamEntries = pages.mapIndexed { idx, url ->
                                ComicStreamEntry.Page(target.number, target.title, url, idx)
                            },
                            loadedChapterNumbers = setOf(target.number),
                            loadError = false
                        )
                    }
                } else {
                    _uiState.update { it.copy(loadError = true) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (active && gen == generation) {
                    _uiState.update { it.copy(loadError = true) }
                }
            } finally {
                if (active && gen == generation) {
                    _uiState.update { it.copy(isLoadingPages = false) }
                }
            }
        }
    }
}

/**
 * Offline pages first, then the provider, then the KomikIndo
 * mirror for yuucdn-hosted pages. Moved verbatim from the screen;
 * BacaKomik chapters keep their own pages because the KomikIndo
 * lookup guesses by title + positional chapter number, which is
 * not a verified cross-provider mapping.
 */
private suspend fun fetchComicChapterPages(
    comicId: String,
    comicTitle: String,
    chapter: ComicChapter
): List<String> {
    val offline = DownloadManager.getDownloadedComicPages(comicId, chapter.path)
    var resolved = offline ?: withTimeoutOrNull(18_000L) {
        KeiyoushiComicApi.fetchChapterPages(chapter.path)
    }.orEmpty()
    if (!chapter.path.contains("bacakomik.", ignoreCase = true) &&
        resolved.any { it.contains("yuucdn.net", ignoreCase = true) }
    ) {
        val slug = SearchAliasHelper.normalize(comicTitle).replace(" ", "-")
        val numStr = chapter.number.toString()
        val padded = numStr.padStart(2, '0')
        val mirror = withTimeoutOrNull(12_000L) {
            com.literate.novel.data.KomikIndoApi
                .fetchChapterPages("https://komikindo.ch/$slug-chapter-$padded/")
                .ifEmpty {
                    com.literate.novel.data.KomikIndoApi
                        .fetchChapterPages("https://komikindo.ch/$slug-chapter-$numStr/")
                }
        }.orEmpty()
        if (mirror.isNotEmpty()) resolved = mirror
    }
    return resolved
}
