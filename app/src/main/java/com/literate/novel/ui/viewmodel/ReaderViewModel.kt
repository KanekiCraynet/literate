package com.literate.novel.ui.viewmodel

import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.literate.novel.data.AppSettings
import com.literate.novel.data.AutoTranslator
import com.literate.novel.data.ChapterItem
import com.literate.novel.data.DownloadManager
import com.literate.novel.data.GuestStorage
import com.literate.novel.data.Novel
import com.literate.novel.data.NovelRepository
import com.literate.novel.data.ReaderPrefs
import com.literate.novel.data.ReaderScrollPosition
import com.literate.novel.data.WordReplaceRule
import com.literate.novel.data.sanitizeUrlForLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Last screen in the singleton-to-ViewModel migration, following
 * Notifikasi, Privasi, Perpustakaan, and Detail (see
 * docs/architecture.md, "UI state pattern").
 *
 * The ViewModel is the writer of this screen's state and talks to
 * the legacy singletons only through the injected seams; the
 * singleton defaults are a strangler transition, not the target
 * shape. No Context is held: the singletons are initialised with
 * the application context in MainActivity, and platform effects
 * (scroll position, keep-screen-on, system bars) stay in the
 * composable, which forwards only their results as events.
 *
 * Reader is not an AnimatedContent overlay: MainActivity swaps it
 * in directly for a (novel, initial chapter) target. The screen
 * still keys this ViewModel per target
 * (`viewModel(key = "reader_<novelId>_<initialChapter>")`) so a
 * different novel or entry chapter gets its own instance and the
 * outgoing one is cancelled on dispose instead of being reset
 * under a new target. Chapter changes inside one visit stay in
 * the same instance. Keyed instances stay in the Activity store
 * for the session, so [onLeave] cancels every job and [onEntry]
 * resets to the entry target, matching the pre-ViewModel remember
 * reset on re-entry.
 *
 * The catalogue, app settings, chapter-list loading, and
 * downloads change while the screen is visible, so the default
 * [readerChanges] seam bridges the singletons' Compose snapshot
 * state into a Flow and the ViewModel reloads on every change,
 * matching the recomposition the screen relied on pre-ViewModel.
 * Collection is gated to entry/dispose like Perpustakaan and
 * Detail: the seam must emit an initial value on collect
 * (snapshotFlow does) and that emission is the entry reload.
 *
 * Every asynchronous writer (chapter load with progressive
 * partial text, title translation, auto-append of the next
 * chapter, next-page navigation) is guarded by a generation
 * counter bumped on chapter change, retry, and leave, so a
 * superseded attempt that ignores cancellation cannot overwrite
 * the current chapter. The pre-ViewModel effects caught
 * CancellationException as a load failure and could clobber the
 * incoming chapter; that is deliberately not preserved.
 *
 * Reader has no one-shot message surface (no snackbar or toast),
 * so unlike Detail there is no message state to gate or clear;
 * the active gate instead drops late async results after leave.
 */
data class ReaderData(
    val novel: Novel?,
    val appSettings: AppSettings = AppSettings(),
    val isLoadingChapters: Boolean = false,
    val hasMoreChapters: Boolean = false,
    val downloadedChapters: Set<Int> = emptySet(),
    val downloadingChapters: Set<Int> = emptySet()
)

/** One auto-appended chapter in the continuous scroll stream. */
data class AppendedChapter(
    val chapter: ChapterItem,
    val paragraphs: List<String>
)

data class ReaderUiState(
    val data: ReaderData,
    val currentChapterNumber: Int,
    val chapterText: String? = null,
    // Paragraphs split off the main thread by the ViewModel:
    // splitting the whole growing partial text in composition on
    // every ML Kit window froze the reader (ANR, 22 Dec 2026).
    val chapterParagraphs: List<String> = emptyList(),
    val appendedChapters: List<AppendedChapter> = emptyList(),
    val isAppendingNext: Boolean = false,
    val isLoadingContent: Boolean = true,
    // Load truly finished (success or error), unlike
    // isLoadingContent, which progressive partials switch off
    // while translation still streams. Scroll restore keys
    // off this, never off the loading UI flag.
    val loadFinished: Boolean = false,
    val loadError: Boolean = false,
    val isFullscreen: Boolean = true,
    val themeName: String = "DARK",
    val fontSizeSp: Int = 16,
    val lineHeightMultiplier: Float = 1.7f,
    val useSerifFont: Boolean = false,
    val customFontFamily: FontFamily? = null,
    val translatedChapterTitle: String = "",
    val wordRules: List<WordReplaceRule> = emptyList(),
    val showSettingsDialog: Boolean = false,
    val showChapterListDialog: Boolean = false,
    val showWordReplaceDialog: Boolean = false,
    val chapterQuery: String = "",
    val wordFrom: String = "",
    val wordTo: String = "",
    val wordWholeWordOnly: Boolean = true
)

/** Paragraph split, unchanged from the screen. */
internal fun splitParagraphs(text: String?): List<String> =
    text?.split(Regex("""\n+"""))
        ?.map { it.trim() }
        ?.filter { it.isNotBlank() }
        ?: emptyList()

/**
 * Scroll restore decision, once per chapter: progressive
 * translation partials grow the paragraph list repeatedly, so
 * restoring on every size change yanked the reader back to the
 * saved position while they scrolled during streaming. Restore
 * only when not yet done for this chapter, paragraphs exist,
 * and either enough of them cover the saved index or the load
 * truly finished, so the index can be clamped. The loading UI
 * flag must not decide this: the first partial switches it off
 * while streaming continues, which clamped the restore to the
 * short partial and spent the once-per-chapter flag.
 */
internal fun shouldRestoreScroll(
    alreadyRestored: Boolean,
    saved: ReaderScrollPosition?,
    currentChapterNumber: Int,
    paragraphCount: Int,
    loadFinished: Boolean
): Boolean {
    if (alreadyRestored || saved == null) return false
    if (saved.chapterNumber != currentChapterNumber) return false
    if (saved.itemIndex <= 0 && saved.scrollOffset <= 0) return false
    if (paragraphCount == 0) return false
    return paragraphCount > saved.itemIndex || loadFinished
}

/** Word replacement with case preservation, unchanged. */
internal fun applyWordReplacements(
    text: String,
    rules: List<WordReplaceRule>
): String {
    var result = text
    for (rule in rules) {
        if (rule.from.isBlank()) continue
        val escaped = Regex.escape(rule.from)
        val pattern = if (rule.wholeWord) {
            Regex("\\b$escaped\\b", RegexOption.IGNORE_CASE)
        } else {
            Regex(escaped, RegexOption.IGNORE_CASE)
        }
        result = pattern.replace(result) { match ->
            val matched = match.value
            when {
                matched.all { !it.isLetter() || it.isUpperCase() } &&
                    matched.any { it.isLetter() } ->
                    rule.to.uppercase()
                matched.firstOrNull()?.isUpperCase() == true ->
                    rule.to.replaceFirstChar {
                        if (it.isLowerCase()) it.titlecase()
                        else it.toString()
                    }
                else -> rule.to
            }
        }
    }
    return result
}

/** Chapter search in the list dialog: title or number substring. */
internal fun filterReaderChapters(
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

/**
 * Exact chapter index; a stored number that is now locked or
 * gone (source-number migration, wait-locked RanahNovel)
 * resumes at the nearest readable chapter at or before it,
 * never silently back at chapter 1.
 */
internal fun readerChapterIndex(
    chapters: List<ChapterItem>,
    chapterNumber: Int
): Int {
    val exact = chapters.indexOfFirst { it.number == chapterNumber }
    if (exact >= 0) return exact
    val before = chapters.indexOfLast { it.number < chapterNumber }
    return if (before >= 0) before else 0
}

/** Unknown stored theme names fall back to DARK, as before. */
internal fun normalizeReaderThemeName(name: String): String =
    if (name in setOf("DARK", "SEPIA", "LIGHT")) name else "DARK"

private val foreignScript =
    Regex("""[\u3040-\u30FF\u4E00-\u9FFF\uAC00-\uD7AF]""")

class ReaderViewModel(
    private val novelId: String,
    private val initialChapterNumber: Int,
    private val loadReaderData: (String) -> ReaderData = { id ->
        // Unknown ID (recovery alias gone or retired provider):
        // never substitute a catalog novel, its URL rows must not
        // append under this ID and the wrong novel must not show.
        val novel = NovelRepository.getNovelById(id)
        ReaderData(
            novel = novel,
            appSettings = NovelRepository.appSettings,
            isLoadingChapters =
                NovelRepository.isLoadingChaptersFor(id),
            hasMoreChapters = NovelRepository.hasMoreChapters(id),
            downloadedChapters = novel?.chaptersList.orEmpty()
                .filter {
                    DownloadManager.isNovelChapterDownloaded(
                        id, it.number, it.externalUrl
                    )
                }.map { it.number }.toSet(),
            downloadingChapters = novel?.chaptersList.orEmpty()
                .filter {
                    DownloadManager.isNovelChapterDownloading(
                        id, it.number
                    )
                }.map { it.number }.toSet()
        )
    },
    private val getNovelExact: (String) -> Novel? =
        { NovelRepository.getNovelById(it) },
    private val loadChapters:
        suspend (String, Boolean) -> Boolean =
        { id, nextPage ->
            NovelRepository.loadChaptersIfNeeded(id, nextPage)
        },
    private val loadChapterContent:
        suspend (String, ChapterItem, ((String) -> Unit)?) -> String? =
        { id, chapter, onPartial ->
            NovelRepository.loadChapterContent(id, chapter, onPartial)
        },
    private val updateReadingProgress:
        (String, Int, Boolean) -> Unit =
        { id, chapter, finished ->
            NovelRepository.updateReadingProgress(id, chapter, finished)
        },
    private val preloadChapter: suspend (String, ChapterItem) -> Unit =
        { id, chapter -> NovelRepository.loadChapterContent(id, chapter) },
    private val downloadChapter:
        suspend (String, ChapterItem) -> Boolean =
        { id, chapter ->
            DownloadManager.downloadNovelChapter(id, chapter)
        },
    private val cancelDownload: (String, Int) -> Unit =
        { id, chapterNumber ->
            DownloadManager.cancelNovelDownload(id, chapterNumber)
        },
    private val translateTitle: suspend (String, String) -> String =
        { text, cacheKey ->
            AutoTranslator.translateEnToId(text, cacheKey = cacheKey)
        },
    private val loadReaderPrefs: () -> ReaderPrefs =
        { GuestStorage.loadReaderPrefs() },
    private val saveReaderPrefs: (ReaderPrefs) -> Unit =
        { GuestStorage.saveReaderPrefs(it) },
    private val loadWordReplacements:
        (String) -> List<WordReplaceRule> =
        { GuestStorage.loadWordReplacements(it) },
    private val saveWordReplacements:
        (String, List<WordReplaceRule>) -> Unit =
        { id, rules -> GuestStorage.saveWordReplacements(id, rules) },
    private val loadScrollPosition:
        (String) -> ReaderScrollPosition? =
        { GuestStorage.loadReaderScrollPosition(it) },
    private val saveScrollPosition:
        (String, ReaderScrollPosition) -> Unit =
        { id, pos -> GuestStorage.saveReaderScrollPosition(id, pos) },
    private val loadCustomFontFamily: () -> FontFamily? =
        { NovelRepository.loadCustomFontFamily() },
    private val logReader: (Boolean, String) -> Unit =
        { isError, message ->
            if (isError) {
                android.util.Log.e("LITERATE_NET", message)
            } else {
                android.util.Log.d("LITERATE_NET", message)
            }
        },
    private val readerChanges: (String) -> Flow<Unit> = { id ->
        snapshotFlow {
            listOf(
                NovelRepository.novels,
                NovelRepository.remoteNovels,
                NovelRepository.isLoadingChaptersFor(id),
                NovelRepository.hasMoreChapters(id),
                NovelRepository.appSettings,
                DownloadManager.downloadedNovelChapters.toMap(),
                DownloadManager.activeDownloads.toMap()
            )
        }.map { }
    },
    // Paragraph split runs here, never on the main thread
    // (ANR, 22 Dec 2026); tests inject an unconfined dispatcher.
    private val splitDispatcher: CoroutineDispatcher =
        Dispatchers.Default
) : ViewModel() {

    private val _uiState: MutableStateFlow<ReaderUiState>
    val uiState: StateFlow<ReaderUiState>

    private var isActive = false
    private var changesJob: Job? = null
    private var loadJob: Job? = null
    private var loadGeneration = 0
    private var loadStarted = false
    private var appendJob: Job? = null
    private var appendGeneration = 0
    private var titleJob: Job? = null
    private var titleGeneration = 0
    private var titleKey: String? = null
    private val downloadJobs = mutableSetOf<Job>()
    private var goNextJob: Job? = null
    private var loadMoreJob: Job? = null
    private val backgroundJobs = mutableSetOf<Job>()
    // Chapter whose paragraphs are on screen, for scroll saves:
    // a dispose save for the outgoing chapter arrives after the
    // state already points at the incoming chapter, so the guard
    // cannot read the current chapter text.
    private var paragraphsChapter: Int? = null
    private var paragraphSeq = 0
    private var savedScroll: ReaderScrollPosition? = null
    // True while the composable still owes this chapter a
    // scroll restore: decided when the chapter becomes
    // current (init/entry/select), cleared by
    // [onScrollRestored]. While pending, a zero save must not
    // overwrite the restore target (see
    // [onScrollPositionChanged]).
    private var scrollRestorePending = false
    private var customFontKey: String? = null

    init {
        val data = loadReaderData(novelId)
        val prefs = loadReaderPrefs()
        customFontKey = fontKey(data.appSettings)
        _uiState = MutableStateFlow(
            ReaderUiState(
                data = data,
                currentChapterNumber =
                    initialChapterNumber.coerceAtLeast(1),
                isFullscreen = data.appSettings.fullscreenReader,
                themeName = normalizeReaderThemeName(prefs.themeName),
                fontSizeSp = prefs.fontSizeSp,
                lineHeightMultiplier = prefs.lineHeightMultiplier,
                useSerifFont = prefs.useSerifFont,
                customFontFamily = loadCustomFontFamily(),
                // Raw title on the first frame, before onEntry
                // refreshes/translates it, as before.
                translatedChapterTitle = data.novel?.chaptersList
                    .orEmpty().let { chapters ->
                        chapters.getOrNull(
                            readerChapterIndex(
                                chapters,
                                initialChapterNumber
                                    .coerceAtLeast(1)
                            )
                        )?.title
                    } ?: "Chapter " +
                        initialChapterNumber.coerceAtLeast(1),
                wordRules = loadWordReplacements(novelId)
            )
        )
        uiState = _uiState.asStateFlow()
        savedScroll = loadScrollPosition(novelId)
        scrollRestorePending = restorePendingFor(
            initialChapterNumber.coerceAtLeast(1)
        )
    }

    private fun restorePendingFor(chapterNumber: Int): Boolean {
        val saved = savedScroll ?: return false
        return saved.chapterNumber == chapterNumber &&
            (saved.itemIndex > 0 || saved.scrollOffset > 0)
    }

    private fun fontKey(settings: AppSettings): String =
        "${settings.readerFontStyle}\n${settings.customFontPath}"

    /**
     * Entry: reset to the entry target (a keyed instance outlives
     * the visit), reload prefs/rules/scroll, start collecting
     * changes — the seam's initial emission is the entry reload —
     * and load the entry chapter, as the pre-ViewModel effects
     * did on every visit.
     */
    fun onEntry() {
        isActive = true
        val data = loadReaderData(novelId)
        val prefs = loadReaderPrefs()
        customFontKey = fontKey(data.appSettings)
        savedScroll = loadScrollPosition(novelId)
        scrollRestorePending = restorePendingFor(
            initialChapterNumber.coerceAtLeast(1)
        )
        loadStarted = false
        paragraphsChapter = null
        _uiState.update { state ->
            state.copy(
                data = data,
                currentChapterNumber =
                    initialChapterNumber.coerceAtLeast(1),
                chapterText = null,
                chapterParagraphs = emptyList(),
                appendedChapters = emptyList(),
                isAppendingNext = false,
                isLoadingContent = true,
                loadFinished = false,
                loadError = false,
                isFullscreen = data.appSettings.fullscreenReader,
                themeName = normalizeReaderThemeName(prefs.themeName),
                fontSizeSp = prefs.fontSizeSp,
                lineHeightMultiplier = prefs.lineHeightMultiplier,
                useSerifFont = prefs.useSerifFont,
                customFontFamily = loadCustomFontFamily(),
                wordRules = loadWordReplacements(novelId),
                showSettingsDialog = false,
                showChapterListDialog = false,
                showWordReplaceDialog = false,
                chapterQuery = "",
                wordFrom = "",
                wordTo = "",
                wordWholeWordOnly = true
            )
        }
        refreshTitle()
        changesJob?.cancel()
        changesJob = viewModelScope.launch {
            readerChanges(novelId).collect { reload() }
        }
        maybeStartLoad()
    }

    /**
     * Dispose: cancel collection and every job, and drop chapter
     * text plus the append chain: keyed instances live for the
     * session, so retaining full text per visited target grows
     * without bound. The scroll dispose save still passes its
     * guard, which reads paragraphsChapter, not the text;
     * [onEntry] reloads.
     */
    fun onLeave() {
        isActive = false
        loadGeneration++
        appendGeneration++
        titleGeneration++
        titleKey = null
        loadJob?.cancel()
        loadJob = null
        appendJob?.cancel()
        appendJob = null
        titleJob?.cancel()
        titleJob = null
        downloadJobs.toList().forEach { it.cancel() }
        downloadJobs.clear()
        goNextJob?.cancel()
        goNextJob = null
        loadMoreJob?.cancel()
        loadMoreJob = null
        // Copy: completion handlers remove jobs from the set.
        backgroundJobs.toList().forEach { it.cancel() }
        backgroundJobs.clear()
        changesJob?.cancel()
        changesJob = null
        loadStarted = false
        _uiState.update { state ->
            state.copy(
                chapterText = null,
                chapterParagraphs = emptyList(),
                appendedChapters = emptyList(),
                isAppendingNext = false,
                // Revisit first frame (before onEntry runs)
                // must read as loading, not as an error with
                // no paragraphs that spends scroll restore.
                isLoadingContent = true,
                loadFinished = false,
                loadError = false,
                showSettingsDialog = false,
                showChapterListDialog = false,
                showWordReplaceDialog = false,
                chapterQuery = "",
                wordFrom = "",
                wordTo = "",
                wordWholeWordOnly = true
            )
        }
    }

    private fun reload() {
        if (!isActive) return
        val data = loadReaderData(novelId)
        val key = fontKey(data.appSettings)
        val font = if (key != customFontKey) {
            customFontKey = key
            loadCustomFontFamily()
        } else {
            _uiState.value.customFontFamily
        }
        _uiState.update {
            it.copy(data = data, customFontFamily = font)
        }
        refreshTitle()
        // The catalogue may only arrive after entry (unknown id,
        // empty catalogue): the load effect composed then, so
        // start the pending load now.
        maybeStartLoad()
    }

    private fun maybeStartLoad() {
        if (!isActive || loadStarted) return
        if (_uiState.value.data.novel == null) return
        loadStarted = true
        startLoad()
    }


    /**
     * Split [text] into paragraphs off the main thread and publish
     * only if no newer partial/final text superseded it meanwhile.
     */
    private fun publishParagraphs(
        text: String,
        generation: Int,
        publishText: Boolean = false
    ) {
        val seq = ++paragraphSeq
        // Parent stays on Main so backgroundJobs bookkeeping and
        // its completion handler never race Main-thread access;
        // only the split itself runs on splitDispatcher.
        val job = viewModelScope.launch {
            val paragraphs = withContext(splitDispatcher) {
                splitParagraphs(text)
            }
            if (generation == loadGeneration && seq == paragraphSeq &&
                isActive
            ) {
                _uiState.update {
                    if (publishText) {
                        // First partial: text, paragraphs and the
                        // loading flag land together, so the reader
                        // never flashes the failed-load screen while
                        // the split is still running.
                        it.copy(
                            chapterText = text,
                            chapterParagraphs = paragraphs,
                            isLoadingContent = false,
                            loadError = false
                        )
                    } else {
                        it.copy(chapterParagraphs = paragraphs)
                    }
                }
            }
        }
        backgroundJobs += job
        job.invokeOnCompletion { backgroundJobs -= job }
    }

    /**
     * Chapter load, replicating the pre-ViewModel effect exactly:
     * chapter-list backfill (fire-and-forget for direct Syosetu,
     * awaited otherwise), progressive partial text, progress update
     * and next-chapter preload on success, error state on blank
     * or exception. Cancellation is not a failure.
     */
    private fun startLoad() {
        val chapterNumber = _uiState.value.currentChapterNumber
        val generation = ++loadGeneration
        loadJob?.cancel()
        _uiState.update {
            it.copy(
                isLoadingContent = true,
                loadFinished = false,
                loadError = false,
                chapterText = null
            )
        }
        loadJob = viewModelScope.launch {
            try {
                var latestNovel = getNovelExact(novelId)
                val isDirectSyo = novelId.startsWith("syo_")
                val needsChapterList =
                    latestNovel?.chaptersList.isNullOrEmpty()
                if (needsChapterList) {
                    if (isDirectSyo) {
                        val job = viewModelScope.launch {
                            loadChapters(novelId, false)
                        }
                        backgroundJobs += job
                        job.invokeOnCompletion {
                            backgroundJobs -= job
                        }
                    } else {
                        loadChapters(novelId, false)
                        latestNovel = getNovelExact(novelId)
                    }
                }
                if (generation != loadGeneration) return@launch

                val latestChapters =
                    latestNovel?.chaptersList.orEmpty()
                var targetCh = latestChapters.find {
                    it.number == chapterNumber
                } ?: if (chapterNumber == 1) {
                    latestChapters.firstOrNull()
                } else {
                    null
                }
                if (targetCh == null && isDirectSyo) {
                    val ncode = novelId.removePrefix("syo_")
                    targetCh = ChapterItem(
                        chapterNumber,
                        "Chapter $chapterNumber",
                        "—",
                        "8 min read",
                        externalUrl =
                            "https://ncode.syosetu.com/$ncode/" +
                                "$chapterNumber/"
                    )
                }
                if (generation != loadGeneration) return@launch

                val resolvedCh = targetCh ?: ChapterItem(
                    chapterNumber,
                    "Chapter $chapterNumber",
                    "—",
                    "8 min read"
                )
                val loaded = loadChapterContent(
                    novelId, resolvedCh
                ) { partialText ->
                    if (generation == loadGeneration &&
                        !_uiState.value.loadFinished && isActive
                    ) {
                        if (partialText.isNotBlank()) {
                            paragraphsChapter = chapterNumber
                        }
                        publishParagraphs(
                            partialText, generation, publishText = true
                        )
                    }
                }
                if (generation != loadGeneration) return@launch
                if (!loaded.isNullOrBlank()) {
                    if (loaded.isNotBlank()) {
                        paragraphsChapter = chapterNumber
                    }
                    // Split off Main, then publish text, paragraphs
                    // and loadFinished together: scroll restore
                    // keys on loadFinished + paragraph count, and
                    // an async split after loadFinished let it
                    // clamp to a stale partial count. Bumping the
                    // sequence drops any pending partial publish.
                    ++paragraphSeq
                    val paragraphs = withContext(splitDispatcher) {
                        splitParagraphs(loaded)
                    }
                    if (generation != loadGeneration) return@launch
                    _uiState.update {
                        it.copy(
                            chapterText = loaded,
                            chapterParagraphs = paragraphs,
                            loadFinished = true,
                            loadError = false
                        )
                    }
                    updateReadingProgress(
                        novelId, resolvedCh.number, false
                    )
                    val idx = latestChapters.indexOfFirst {
                        it.number == resolvedCh.number
                    }
                    val nextCh = if (idx >= 0) {
                        latestChapters.getOrNull(idx + 1)
                    } else {
                        null
                    }
                    if (_uiState.value.data.appSettings
                            .autoPreloadNext &&
                        nextCh != null
                    ) {
                        val job = viewModelScope.launch {
                            try {
                                preloadChapter(novelId, nextCh)
                            } catch (_: Exception) {
                                // Cache warm-up only, as before.
                            }
                        }
                        backgroundJobs += job
                        job.invokeOnCompletion {
                            backgroundJobs -= job
                        }
                    }
                } else {
                    logReader(
                        false,
                        "Reader load failed novelId=$novelId " +
                            "ch=${resolvedCh.number} url=" +
                            sanitizeUrlForLog(
                                resolvedCh.externalUrl.orEmpty()
                            ) +
                            " listSize=${latestChapters.size}"
                    )
                    ++paragraphSeq
                    _uiState.update {
                        it.copy(
                            chapterText = null,
                            chapterParagraphs = emptyList(),
                            loadFinished = true,
                            loadError = true
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == loadGeneration) {
                    logReader(
                        true,
                        "Reader exception novelId=$novelId: " +
                            "${e.javaClass.simpleName}: ${e.message}"
                    )
                    ++paragraphSeq
                    _uiState.update {
                        it.copy(
                            chapterText = null,
                            chapterParagraphs = emptyList(),
                            loadFinished = true,
                            loadError = true
                        )
                    }
                }
            } finally {
                if (generation == loadGeneration) {
                    _uiState.update {
                        it.copy(isLoadingContent = false)
                    }
                }
            }
        }
    }

    /** Retry button on the error state. */
    fun onRetryClick() {
        if (!isActive) return
        cancelAppend()
        loadStarted = true
        startLoad()
    }

    private fun cancelAppend() {
        appendGeneration++
        appendJob?.cancel()
        appendJob = null
        _uiState.update { it.copy(isAppendingNext = false) }
    }

    private fun selectChapter(chapterNumber: Int) {
        if (!isActive) return
        if (chapterNumber == _uiState.value.currentChapterNumber) {
            return
        }
        goNextJob?.cancel()
        goNextJob = null
        cancelAppend()
        scrollRestorePending = restorePendingFor(chapterNumber)
        loadStarted = false
        _uiState.update {
            it.copy(
                currentChapterNumber = chapterNumber,
                chapterText = null,
                chapterParagraphs = emptyList(),
                appendedChapters = emptyList(),
                isLoadingContent = true,
                loadFinished = false,
                loadError = false
            )
        }
        refreshTitle()
        maybeStartLoad()
    }

    fun onChapterSelected(chapterNumber: Int) {
        _uiState.update { it.copy(showChapterListDialog = false) }
        selectChapter(chapterNumber)
    }

    fun onPrevChapterClick() {
        val state = _uiState.value
        val chapters = state.data.novel?.chaptersList.orEmpty()
        val index = readerChapterIndex(
            chapters, state.currentChapterNumber
        )
        if (index > 0) {
            selectChapter(chapters[index - 1].number)
        }
    }

    /**
     * Next chapter; at the end of the loaded list, fetch the next
     * page first. A completion that lands after the user moved
     * elsewhere is dropped instead of applying a stale index.
     */
    fun onNextChapterClick() {
        val state = _uiState.value
        val chapters = state.data.novel?.chaptersList.orEmpty()
        val index = readerChapterIndex(
            chapters, state.currentChapterNumber
        )
        if (index < chapters.lastIndex) {
            selectChapter(chapters[index + 1].number)
            return
        }
        if (!state.data.hasMoreChapters || !isActive) return
        val fromChapter = state.currentChapterNumber
        goNextJob?.cancel()
        goNextJob = viewModelScope.launch {
            loadChapters(novelId, true)
            if (!isActive ||
                _uiState.value.currentChapterNumber != fromChapter
            ) {
                return@launch
            }
            val updated = getNovelExact(novelId)
                ?.chaptersList.orEmpty()
            if (index + 1 < updated.size) {
                selectChapter(updated[index + 1].number)
            }
        }
    }

    /** Load-more row in the chapter list dialog. */
    fun onLoadMoreChaptersClick() {
        if (!isActive) return
        loadMoreJob?.cancel()
        loadMoreJob = viewModelScope.launch {
            loadChapters(novelId, true)
        }
    }

    /**
     * Download the current chapter in the background; tapping again
     * while it downloads cancels it. No message, as before.
     */
    fun onDownloadCurrentChapterClick() {
        val state = _uiState.value
        val chapters = state.data.novel?.chaptersList.orEmpty()
        val chapter = chapters.getOrNull(
            readerChapterIndex(chapters, state.currentChapterNumber)
        ) ?: return
        if (chapter.number in state.data.downloadingChapters) {
            cancelDownload(novelId, chapter.number)
            if (isActive) reload()
            return
        }
        if (chapter.number in state.data.downloadedChapters) {
            return
        }
        // Downloads of different chapters run in parallel, as
        // before; DownloadManager guards per chapter. Cancelling
        // the previous click here regressed that and could leave
        // its activeDownloads entry stuck.
        val job = viewModelScope.launch {
            downloadChapter(novelId, chapter)
            if (isActive) reload()
        }
        downloadJobs += job
        job.invokeOnCompletion { downloadJobs -= job }
    }

    /**
     * Auto-append trigger from the composable's stream effect:
     * [initial] fires when the stream becomes ready and appends
     * only while nothing is appended yet; the near-end trigger
     * appends the chapter after the last appended one. The
     * pre-ViewModel closure captured a stale appended list, so it
     * reloaded the same next chapter forever and never appended
     * a second one; reading current state here is the intended
     * continuous scroll and a deliberate behaviour fix.
     */
    fun onStreamReady() = maybeAppendNext(initial = true)

    fun onNearEndOfStream() = maybeAppendNext(initial = false)

    private fun maybeAppendNext(initial: Boolean) {
        val state = _uiState.value
        if (!isActive || state.isLoadingContent ||
            state.isAppendingNext ||
            !state.data.appSettings.autoNextChapterScroll ||
            state.chapterText.isNullOrBlank()
        ) {
            return
        }
        if (initial && state.appendedChapters.isNotEmpty()) return
        val lastChNum = state.appendedChapters.lastOrNull()
            ?.chapter?.number ?: state.currentChapterNumber
        val latestChapters = getNovelExact(novelId)?.chaptersList
            ?: state.data.novel?.chaptersList.orEmpty()
        val lastIdx = latestChapters.indexOfFirst {
            it.number == lastChNum
        }
        val nextCh = if (lastIdx >= 0) {
            latestChapters.getOrNull(lastIdx + 1)
        } else {
            null
        } ?: return
        if (state.appendedChapters.any {
                it.chapter.number == nextCh.number
            }
        ) {
            return
        }
        val rules = state.wordRules
        val generation = ++appendGeneration
        _uiState.update { it.copy(isAppendingNext = true) }
        appendJob = viewModelScope.launch {
            try {
                val nextText =
                    loadChapterContent(novelId, nextCh, null)
                if (generation != appendGeneration || !isActive) {
                    return@launch
                }
                if (!nextText.isNullOrBlank()) {
                    val nextParas = withContext(splitDispatcher) {
                        splitParagraphs(nextText).map {
                            if (rules.isEmpty()) it
                            else applyWordReplacements(it, rules)
                        }
                    }
                    if (nextParas.isNotEmpty()) {
                        _uiState.update { current ->
                            if (current.appendedChapters.any {
                                    it.chapter.number == nextCh.number
                                }
                            ) {
                                current
                            } else {
                                current.copy(
                                    appendedChapters =
                                        current.appendedChapters +
                                            AppendedChapter(
                                                nextCh, nextParas
                                            )
                                )
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A failed append leaves the stream as-is and
                // the near-end trigger may retry, instead of
                // killing the stream effect as before.
            } finally {
                if (generation == appendGeneration) {
                    _uiState.update {
                        it.copy(isAppendingNext = false)
                    }
                }
            }
        }
    }

    /**
     * Chapter title translation, as before: only foreign-script
     * titles are translated, a blank or failed result keeps the
     * raw title. Keyed by novel, chapter, and raw title so a
     * catalogue reload that renames the chapter re-translates.
     */
    private fun refreshTitle() {
        val state = _uiState.value
        val chapters = state.data.novel?.chaptersList.orEmpty()
        val rawTitle = chapters.getOrNull(
            readerChapterIndex(chapters, state.currentChapterNumber)
        )?.title ?: "Chapter ${state.currentChapterNumber}"
        val key = "$novelId\n${state.currentChapterNumber}\n$rawTitle"
        if (key == titleKey) return
        titleKey = key
        val generation = ++titleGeneration
        titleJob?.cancel()
        titleJob = null
        _uiState.update { it.copy(translatedChapterTitle = rawTitle) }
        if (!rawTitle.contains(foreignScript)) return
        val chapterNumber = state.currentChapterNumber
        titleJob = viewModelScope.launch {
            val translated = try {
                translateTitle(
                    rawTitle, "title_${novelId}_$chapterNumber"
                ).trim()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ""
            }
            if (generation != titleGeneration || !isActive) {
                return@launch
            }
            if (translated.isNotBlank()) {
                _uiState.update {
                    it.copy(translatedChapterTitle = translated)
                }
            }
        }
    }

    /**
     * The visible chapter moved into an appended chapter:
     * progress follows it, as before.
     */
    fun onVisibleChapterChanged(visibleChapterNumber: Int) {
        if (!isActive) return
        if (visibleChapterNumber !=
            _uiState.value.currentChapterNumber
        ) {
            updateReadingProgress(
                novelId, visibleChapterNumber, false
            )
        }
    }

    /**
     * Final chapter read to the end marks the novel finished,
     * under the same conditions as before.
     */
    fun onChapterProgressChanged(
        visibleChapterNumber: Int,
        progressPercent: Int
    ) {
        val state = _uiState.value
        if (!isActive || state.isLoadingContent ||
            state.data.hasMoreChapters || progressPercent < 100
        ) {
            return
        }
        val novel = state.data.novel ?: return
        val chapters = novel.chaptersList
        val lastChNum = chapters.lastOrNull()?.number
            ?: novel.chapters.coerceAtLeast(1)
        val atFinalChapter = visibleChapterNumber >= lastChNum
        if (atFinalChapter) {
            updateReadingProgress(
                novelId, visibleChapterNumber, true
            )
        }
    }

    /**
     * Saved scroll position for the composable's restore effect.
     * Kept out of UiState: it is updated by debounced scroll
     * saves, and putting it in state would recompose the reader
     * on every save while scrolling.
     */
    fun savedScrollPosition(): ReaderScrollPosition? = savedScroll

    /** The composable landed the once-per-chapter restore. */
    fun onScrollRestored() {
        scrollRestorePending = false
    }

    /**
     * Debounced scroll save and dispose save from the composable.
     * Accepted even after [onLeave] because the two dispose
     * callbacks can run in either order. The pre-ViewModel save
     * closures captured the initially-empty paragraph list, so
     * they never saved at all; guarding on the chapter that
     * actually had paragraphs makes restore work as intended.
     */
    fun onScrollPositionChanged(
        chapterNumber: Int,
        itemIndex: Int,
        scrollOffset: Int
    ) {
        if (paragraphsChapter != chapterNumber) return
        // The save effect emits the initial (0, 0) position,
        // debounced; a short progressive partial arriving
        // first passes the guard above while restore still
        // waits for the final text, so that emission (and a
        // dispose save before restore) would overwrite the
        // saved position in memory and on disk, and restore
        // would then refuse the zero target forever. Reject
        // zero saves for the pending chapter until the
        // composable reports the restore landed; after that
        // scrolling back to the top saves normally.
        if (scrollRestorePending && itemIndex == 0 &&
            scrollOffset == 0 &&
            savedScroll?.chapterNumber == chapterNumber
        ) {
            return
        }
        val pos = ReaderScrollPosition(
            chapterNumber, itemIndex, scrollOffset
        )
        savedScroll = pos
        saveScrollPosition(novelId, pos)
    }

    fun onFullscreenChange(fullscreen: Boolean) =
        _uiState.update { it.copy(isFullscreen = fullscreen) }

    fun onToggleFullscreen() = _uiState.update {
        it.copy(isFullscreen = !it.isFullscreen)
    }

    /** Back exits fullscreen first; true when handled here. */
    fun onBackPressed(): Boolean {
        if (!_uiState.value.isFullscreen) return false
        _uiState.update { it.copy(isFullscreen = false) }
        return true
    }

    fun onSettingsDialogShown() = _uiState.update {
        it.copy(showSettingsDialog = true)
    }

    fun onSettingsDialogDismissed() = _uiState.update {
        it.copy(showSettingsDialog = false)
    }

    fun onChapterListDialogShown() = _uiState.update {
        it.copy(showChapterListDialog = true, chapterQuery = "")
    }

    fun onChapterListDialogDismissed() = _uiState.update {
        it.copy(showChapterListDialog = false)
    }

    fun onWordReplaceDialogShown() = _uiState.update {
        it.copy(
            showWordReplaceDialog = true,
            wordFrom = "",
            wordTo = "",
            wordWholeWordOnly = true
        )
    }

    fun onWordReplaceDialogDismissed() = _uiState.update {
        it.copy(showWordReplaceDialog = false)
    }

    fun onChapterQueryChange(query: String) =
        _uiState.update { it.copy(chapterQuery = query) }

    private fun savePrefs(state: ReaderUiState) {
        saveReaderPrefs(
            ReaderPrefs(
                themeName = state.themeName,
                fontSizeSp = state.fontSizeSp,
                lineHeightMultiplier = state.lineHeightMultiplier,
                useSerifFont = state.useSerifFont
            )
        )
    }

    fun onThemeSelected(themeName: String) {
        _uiState.update {
            it.copy(themeName = normalizeReaderThemeName(themeName))
        }
        savePrefs(_uiState.value)
    }

    fun onFontSizeDecrease() {
        if (_uiState.value.fontSizeSp <= 13) return
        _uiState.update { it.copy(fontSizeSp = it.fontSizeSp - 1) }
        savePrefs(_uiState.value)
    }

    fun onFontSizeIncrease() {
        if (_uiState.value.fontSizeSp >= 24) return
        _uiState.update { it.copy(fontSizeSp = it.fontSizeSp + 1) }
        savePrefs(_uiState.value)
    }

    fun onSerifFontSelected(useSerif: Boolean) {
        _uiState.update { it.copy(useSerifFont = useSerif) }
        savePrefs(_uiState.value)
    }

    fun onLineHeightSelected(multiplier: Float) {
        _uiState.update { it.copy(lineHeightMultiplier = multiplier) }
        savePrefs(_uiState.value)
    }

    fun onWordFromChange(value: String) =
        _uiState.update { it.copy(wordFrom = value) }

    fun onWordToChange(value: String) =
        _uiState.update { it.copy(wordTo = value) }

    fun onWordWholeWordChange(value: Boolean) =
        _uiState.update { it.copy(wordWholeWordOnly = value) }

    /** Add or replace a word rule, as before. */
    fun onAddWordRuleClick() {
        val state = _uiState.value
        val cleanFrom = state.wordFrom.trim()
        val cleanTo = state.wordTo.trim()
        if (cleanFrom.isEmpty() || cleanTo.isEmpty()) return
        val updated = state.wordRules.filterNot {
            it.from.equals(cleanFrom, ignoreCase = true)
        } + WordReplaceRule(
            from = cleanFrom,
            to = cleanTo,
            wholeWord = state.wordWholeWordOnly
        )
        _uiState.update {
            it.copy(wordRules = updated, wordFrom = "", wordTo = "")
        }
        saveWordReplacements(novelId, updated)
    }

    fun onRemoveWordRuleClick(index: Int) {
        val updated = _uiState.value.wordRules
            .filterIndexed { i, _ -> i != index }
        _uiState.update { it.copy(wordRules = updated) }
        saveWordReplacements(novelId, updated)
    }
}
