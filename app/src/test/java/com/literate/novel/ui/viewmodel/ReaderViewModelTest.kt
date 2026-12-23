package com.literate.novel.ui.viewmodel

import com.literate.novel.data.AppSettings
import com.literate.novel.data.AutoTranslator
import com.literate.novel.data.LoadedChapter
import com.literate.novel.data.ChapterItem
import com.literate.novel.data.Novel
import com.literate.novel.data.ReaderPrefs
import com.literate.novel.data.ReaderScrollPosition
import com.literate.novel.data.WordReplaceRule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderViewModelTest {

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun novel(
        id: String = "a",
        chapterCount: Int = 3,
        totalChapters: Int = chapterCount,
        titles: Map<Int, String> = emptyMap(),
        postIds: Boolean = false
    ) = Novel(
        id = id,
        title = "Novel $id",
        coverUrl = "",
        rating = 0.0,
        totalVotes = 0,
        status = "Ongoing",
        chapters = totalChapters,
        genres = emptyList(),
        author = "",
        originalLanguage = "ID",
        releaseYear = 2026,
        synopsis = "Sinopsis",
        chaptersList = (1..chapterCount).map {
            ChapterItem(
                number = it,
                title = titles[it] ?: "Chapter $it",
                postId = if (postIds) it * 10 else null
            )
        }
    )

    private class Fake {
        var dataNovel: Novel? = null
        var exactNovel: Novel? = null
        var appSettings = AppSettings()
        var isLoadingChapters = false
        var hasMoreChapters = false
        var downloaded = emptySet<Int>()
        var downloading = emptySet<Int>()
        var loadDataCount = 0
        var customFontCount = 0
        val chapterListCalls = mutableListOf<Boolean>()
        var loadChaptersHandler: suspend (Boolean) -> Boolean =
            { true }
        val contentCalls = mutableListOf<Pair<String, ChapterItem>>()
        var contentHandler:
            suspend (ChapterItem, ((String) -> Unit)?) -> String? =
            { chapter, _ ->
                "Isi chapter ${chapter.number}\n\nParagraf dua"
            }
        var notice: String? = null
        val progress = mutableListOf<Triple<String, Int, Boolean>>()
        val preloads = mutableListOf<Int>()
        val downloads = mutableListOf<Int>()
        var downloadHandler: suspend (ChapterItem) -> Boolean =
            { true }
        val translateCalls = mutableListOf<Pair<String, String>>()
        var translateHandler: suspend (String, String) -> String =
            { _, _ -> "Judul terjemahan" }
        var prefs = ReaderPrefs()
        val savedPrefs = mutableListOf<ReaderPrefs>()
        var wordRules = emptyList<WordReplaceRule>()
        val savedWordRules =
            mutableListOf<List<WordReplaceRule>>()
        var scroll: ReaderScrollPosition? = null
        val savedScrolls = mutableListOf<ReaderScrollPosition>()
        val logs = mutableListOf<Pair<Boolean, String>>()
        val changes = MutableSharedFlow<Unit>(
            extraBufferCapacity = 16
        )
    }

    private fun viewModel(
        fake: Fake,
        novelId: String = "a",
        initialChapter: Int = 1
    ): ReaderViewModel {
        if (fake.dataNovel == null && fake.exactNovel != null) {
            fake.dataNovel = fake.exactNovel
        }
        return ReaderViewModel(
            novelId = novelId,
            initialChapterNumber = initialChapter,
            loadReaderData = {
                fake.loadDataCount++
                ReaderData(
                    novel = fake.dataNovel,
                    appSettings = fake.appSettings,
                    isLoadingChapters = fake.isLoadingChapters,
                    hasMoreChapters = fake.hasMoreChapters,
                    downloadedChapters = fake.downloaded,
                    downloadingChapters = fake.downloading
                )
            },
            getNovelExact = { fake.exactNovel },
            loadChapters = { _, nextPage ->
                fake.chapterListCalls += nextPage
                fake.loadChaptersHandler(nextPage)
            },
            loadChapterContent = { id, chapter, onPartial ->
                fake.contentCalls += id to chapter
                LoadedChapter(
                    fake.contentHandler(chapter, onPartial),
                    notice = fake.notice
                )
            },
            updateReadingProgress = { id, chapter, finished ->
                fake.progress += Triple(id, chapter, finished)
            },
            preloadChapter = { _, chapter -> fake.preloads += chapter.number },
            downloadChapter = { _, chapter ->
                fake.downloads += chapter.number
                fake.downloadHandler(chapter)
            },
            translateTitle = { text, cacheKey ->
                fake.translateCalls += text to cacheKey
                val out = fake.translateHandler(text, cacheKey)
                AutoTranslator.Translated(
                    out, complete = out.isNotBlank()
                )
            },
            loadReaderPrefs = { fake.prefs },
            saveReaderPrefs = { fake.savedPrefs += it },
            loadWordReplacements = { fake.wordRules },
            saveWordReplacements = { _, rules ->
                fake.savedWordRules += rules
            },
            loadScrollPosition = { fake.scroll },
            saveScrollPosition = { _, pos ->
                fake.savedScrolls += pos
            },
            loadCustomFontFamily = {
                fake.customFontCount++
                null
            },
            logReader = { isError, message ->
                fake.logs += isError to message
            },
            readerChanges = { fake.changes },
            splitDispatcher = UnconfinedTestDispatcher()
        )
    }

    private fun entered(
        fake: Fake,
        novelId: String = "a",
        initialChapter: Int = 1
    ): ReaderViewModel {
        val vm = viewModel(fake, novelId, initialChapter)
        vm.onEntry()
        return vm
    }

    @Test
    fun entryLoadsChapterAndRecordsProgress() {
        val fake = Fake()
        fake.exactNovel = novel()
        val vm = entered(fake, initialChapter = 2)
        val state = vm.uiState.value
        assertEquals(2, state.currentChapterNumber)
        assertEquals(
            "Isi chapter 2\n\nParagraf dua", state.chapterText
        )
        assertFalse(state.isLoadingContent)
        assertFalse(state.loadError)
        assertEquals(listOf(Triple("a", 2, false)), fake.progress)
        assertEquals("Chapter 2", state.translatedChapterTitle)
        assertTrue(fake.translateCalls.isEmpty())
    }

    @Test
    fun paragraphsArePublishedPreSplit() {
        val fake = Fake()
        fake.exactNovel = novel()
        val vm = entered(fake, initialChapter = 2)
        // Split runs on the injected split dispatcher (Default
        // in production, unconfined here), off the main thread.
        assertEquals(
            listOf("Isi chapter 2", "Paragraf dua"),
            vm.uiState.value.chapterParagraphs
        )
    }

    @Test
    fun progressivePartialTextShowsBeforeFinal() {
        val fake = Fake()
        fake.exactNovel = novel()
        val gate = CompletableDeferred<String?>()
        fake.contentHandler = { _, onPartial ->
            onPartial?.invoke("Sebagian terjemahan")
            gate.await()
        }
        val vm = entered(fake)
        assertEquals(
            "Sebagian terjemahan", vm.uiState.value.chapterText
        )
        // Production order: the first partial switches the
        // loading UI off while streaming continues, so scroll
        // restore must wait on loadFinished, not that flag.
        assertFalse(vm.uiState.value.isLoadingContent)
        assertFalse(vm.uiState.value.loadFinished)
        assertFalse(
            shouldRestoreScroll(
                false, ReaderScrollPosition(1, 7, 42), 1,
                paragraphCount = 1,
                loadFinished = vm.uiState.value.loadFinished
            )
        )
        gate.complete(
            (1..20).joinToString("\n\n") { "Paragraf $it" }
        )
        assertTrue(vm.uiState.value.loadFinished)
        assertTrue(
            shouldRestoreScroll(
                false, ReaderScrollPosition(1, 7, 42), 1,
                paragraphCount = 20,
                loadFinished = vm.uiState.value.loadFinished
            )
        )
    }

    @Test
    fun chapterChangeDropsStaleLoadThatIgnoresCancellation() {
        val fake = Fake()
        fake.exactNovel = novel()
        val gate = CompletableDeferred<String?>()
        fake.contentHandler = { chapter, _ ->
            if (chapter.number == 1) {
                withContext(NonCancellable) { gate.await() }
            } else {
                "Isi chapter ${chapter.number}"
            }
        }
        val vm = entered(fake)
        assertTrue(vm.uiState.value.isLoadingContent)
        vm.onChapterSelected(2)
        assertEquals("Isi chapter 2", vm.uiState.value.chapterText)
        gate.complete("Isi basi chapter 1")
        assertEquals(2, vm.uiState.value.currentChapterNumber)
        assertEquals("Isi chapter 2", vm.uiState.value.chapterText)
        assertFalse(vm.uiState.value.loadError)
        // Progress only for the chapter that actually landed.
        assertEquals(listOf(Triple("a", 2, false)), fake.progress)
    }

    @Test
    fun novelChangeUsesSeparateInstanceAndLeaveCancelsOld() {
        val fakeA = Fake()
        fakeA.exactNovel = novel("a")
        var cancelledA = false
        fakeA.contentHandler = { _, _ ->
            try {
                awaitCancellation()
            } finally {
                cancelledA = true
            }
        }
        val vmA = entered(fakeA, novelId = "a")
        val fakeB = Fake()
        fakeB.exactNovel = novel("b")
        val vmB = entered(fakeB, novelId = "b")
        vmA.onLeave()
        assertTrue(cancelledA)
        assertEquals(
            "Isi chapter 1\n\nParagraf dua",
            vmB.uiState.value.chapterText
        )
    }

    @Test
    fun leaveCancelsLoadCollectorAndDownload() {
        val fake = Fake()
        fake.exactNovel = novel()
        var loadCancelled = false
        fake.contentHandler = { _, _ ->
            try {
                awaitCancellation()
            } finally {
                loadCancelled = true
            }
        }
        val vm = entered(fake)
        vm.onLeave()
        assertTrue(loadCancelled)
        val loadsBefore = fake.loadDataCount
        fake.changes.tryEmit(Unit)
        assertEquals(loadsBefore, fake.loadDataCount)

        val fake2 = Fake()
        fake2.exactNovel = novel()
        var downloadCancelled = false
        fake2.downloadHandler = {
            try {
                awaitCancellation()
            } finally {
                downloadCancelled = true
            }
        }
        val vm2 = entered(fake2)
        vm2.onDownloadCurrentChapterClick()
        vm2.onLeave()
        assertTrue(downloadCancelled)
    }

    @Test
    fun reEntryResetsToEntryTargetAndReloads() {
        val fake = Fake()
        fake.exactNovel = novel()
        val vm = entered(fake, initialChapter = 1)
        vm.onChapterSelected(3)
        vm.onChapterListDialogShown()
        vm.onChapterQueryChange("2")
        vm.onLeave()
        fake.prefs = ReaderPrefs(themeName = "SEPIA", fontSizeSp = 20)
        vm.onEntry()
        val state = vm.uiState.value
        assertEquals(1, state.currentChapterNumber)
        assertEquals(
            "Isi chapter 1\n\nParagraf dua", state.chapterText
        )
        assertEquals("SEPIA", state.themeName)
        assertEquals(20, state.fontSizeSp)
        assertFalse(state.showChapterListDialog)
        assertEquals("", state.chapterQuery)
        assertTrue(state.appendedChapters.isEmpty())
    }

    @Test
    fun blankAndExceptionLoadsShowErrorAndRetryRecovers() {
        val fake = Fake()
        fake.exactNovel = novel()
        fake.contentHandler = { _, _ -> null }
        val vm = entered(fake)
        assertTrue(vm.uiState.value.loadError)
        assertTrue(vm.uiState.value.loadFinished)
        assertNull(vm.uiState.value.chapterText)
        assertEquals(1, fake.logs.size)
        assertFalse(fake.logs[0].first)

        fake.contentHandler = { _, _ ->
            throw IllegalStateException("boom")
        }
        vm.onRetryClick()
        assertTrue(vm.uiState.value.loadError)
        assertEquals(2, fake.logs.size)
        assertTrue(fake.logs[1].first)

        fake.contentHandler = { chapter, _ ->
            "Isi chapter ${chapter.number}"
        }
        vm.onRetryClick()
        assertFalse(vm.uiState.value.loadError)
        assertEquals("Isi chapter 1", vm.uiState.value.chapterText)
    }

    @Test
    fun emptyCatalogueWaitsThenLoadsWhenNovelArrives() {
        val fake = Fake()
        val vm = entered(fake)
        assertNull(vm.uiState.value.data.novel)
        assertTrue(fake.contentCalls.isEmpty())
        fake.dataNovel = novel()
        fake.exactNovel = novel()
        fake.changes.tryEmit(Unit)
        assertEquals(
            "Isi chapter 1\n\nParagraf dua",
            vm.uiState.value.chapterText
        )
    }

    @Test
    fun unknownIdFallsBackToFirstNovelButLoadsByRequestedId() {
        val fake = Fake()
        fake.dataNovel = novel("other")
        fake.exactNovel = null
        val vm = entered(fake, novelId = "missing")
        assertEquals("other", vm.uiState.value.data.novel?.id)
        assertEquals("missing", fake.contentCalls[0].first)
        assertEquals(
            listOf(Triple("missing", 1, false)), fake.progress
        )
    }

    @Test
    fun chapterListBackfillAwaitedBeforeResolving() {
        val fake = Fake()
        fake.exactNovel = novel(chapterCount = 0, totalChapters = 3)
        fake.dataNovel = fake.exactNovel
        fake.loadChaptersHandler = {
            fake.exactNovel = novel()
            true
        }
        val vm = entered(fake, initialChapter = 2)
        assertEquals(listOf(false), fake.chapterListCalls)
        assertEquals(2, fake.contentCalls[0].second.number)
        assertEquals(
            "Isi chapter 2\n\nParagraf dua",
            vm.uiState.value.chapterText
        )
    }

    @Test
    fun directSyosetuSynthesisesChapterAndBackfillsAsync() {
        val fake = Fake()
        fake.exactNovel =
            novel("syo_abc", chapterCount = 0, totalChapters = 9)
        fake.dataNovel = fake.exactNovel
        val vm = entered(
            fake, novelId = "syo_abc", initialChapter = 4
        )
        assertEquals(listOf(false), fake.chapterListCalls)
        val chapter = fake.contentCalls[0].second
        assertEquals(4, chapter.number)
        assertEquals(
            "https://ncode.syosetu.com/abc/4/", chapter.externalUrl
        )
        assertEquals(
            "Isi chapter 4\n\nParagraf dua",
            vm.uiState.value.chapterText
        )
    }

    @Test
    fun chapterListLoadResolvesDeepChapter() {
        val fake = Fake()
        fake.exactNovel = novel(chapterCount = 0, totalChapters = 50)
        fake.dataNovel = fake.exactNovel
        fake.loadChaptersHandler = {
            fake.exactNovel = novel(chapterCount = 50)
            true
        }
        val vm = entered(fake, initialChapter = 30)
        assertEquals(listOf(false), fake.chapterListCalls)
        assertEquals(30, fake.contentCalls[0].second.number)
        assertEquals(
            "Isi chapter 30\n\nParagraf dua",
            vm.uiState.value.chapterText
        )
    }

    @Test
    fun preloadsNextChapterOnlyWhenEnabled() {
        val fake = Fake()
        fake.exactNovel = novel(postIds = true)
        entered(fake)
        assertEquals(listOf(2), fake.preloads)

        val fake2 = Fake()
        fake2.exactNovel = novel(postIds = true)
        fake2.appSettings =
            AppSettings(autoPreloadNext = false)
        entered(fake2)
        assertTrue(fake2.preloads.isEmpty())
    }

    @Test
    fun prevNextBoundsAndSameChapterSelectDoesNotReload() {
        val fake = Fake()
        fake.exactNovel = novel()
        val vm = entered(fake)
        vm.onPrevChapterClick()
        assertEquals(1, vm.uiState.value.currentChapterNumber)
        val calls = fake.contentCalls.size
        vm.onChapterListDialogShown()
        vm.onChapterSelected(1)
        assertEquals(calls, fake.contentCalls.size)
        assertFalse(vm.uiState.value.showChapterListDialog)
        vm.onNextChapterClick()
        assertEquals(2, vm.uiState.value.currentChapterNumber)
        vm.onNextChapterClick()
        assertEquals(3, vm.uiState.value.currentChapterNumber)
        vm.onNextChapterClick()
        assertEquals(3, vm.uiState.value.currentChapterNumber)
        vm.onPrevChapterClick()
        assertEquals(2, vm.uiState.value.currentChapterNumber)
    }

    @Test
    fun nextAtListEndLoadsNextPageThenAdvances() {
        val fake = Fake()
        fake.exactNovel = novel(chapterCount = 2, totalChapters = 3)
        fake.dataNovel = fake.exactNovel
        fake.hasMoreChapters = true
        fake.loadChaptersHandler = {
            fake.exactNovel = novel(chapterCount = 3)
            true
        }
        val vm = entered(fake, initialChapter = 2)
        vm.onNextChapterClick()
        assertEquals(listOf(true), fake.chapterListCalls)
        assertEquals(3, vm.uiState.value.currentChapterNumber)
    }

    @Test
    fun staleNextPageCompletionDoesNotMoveUser() {
        val fake = Fake()
        fake.exactNovel = novel(chapterCount = 2, totalChapters = 3)
        fake.dataNovel = fake.exactNovel
        fake.hasMoreChapters = true
        val gate = CompletableDeferred<Boolean>()
        fake.loadChaptersHandler = {
            withContext(NonCancellable) { gate.await() }
        }
        val vm = entered(fake, initialChapter = 2)
        vm.onNextChapterClick()
        vm.onPrevChapterClick()
        assertEquals(1, vm.uiState.value.currentChapterNumber)
        fake.exactNovel = novel(chapterCount = 3)
        gate.complete(true)
        assertEquals(1, vm.uiState.value.currentChapterNumber)
    }

    @Test
    fun foreignTitleTranslatedBlankOrFailureKeepsRaw() {
        val fake = Fake()
        fake.exactNovel = novel(
            titles = mapOf(1 to "第一章 始まり")
        )
        val vm = entered(fake)
        assertEquals(
            "Judul terjemahan",
            vm.uiState.value.translatedChapterTitle
        )
        assertEquals(
            "title_a_1", fake.translateCalls[0].second
        )

        val fake2 = Fake()
        fake2.exactNovel = novel(
            titles = mapOf(1 to "第一章 始まり")
        )
        fake2.translateHandler = { _, _ -> "  " }
        val vm2 = entered(fake2)
        assertEquals(
            "第一章 始まり",
            vm2.uiState.value.translatedChapterTitle
        )
        // Raw title is labelled, not silently presented as a
        // translation (VoxNexus-only, 24 Dec 2026).
        assertTrue(
            vm2.uiState.value.titleTranslationNotice != null
        )

        val fake3 = Fake()
        fake3.exactNovel = novel(
            titles = mapOf(1 to "第一章 始まり")
        )
        fake3.translateHandler = { _, _ ->
            throw IllegalStateException("nope")
        }
        val vm3 = entered(fake3)
        assertEquals(
            "第一章 始まり",
            vm3.uiState.value.translatedChapterTitle
        )
    }

    @Test
    fun staleTitleTranslationDroppedOnChapterChange() {
        val fake = Fake()
        fake.exactNovel = novel(
            titles = mapOf(
                1 to "第一章",
                2 to "第二章"
            )
        )
        val gate = CompletableDeferred<String>()
        fake.translateHandler = { text, _ ->
            if (text == "第一章") {
                withContext(NonCancellable) { gate.await() }
            } else {
                "Bab dua"
            }
        }
        val vm = entered(fake)
        vm.onChapterSelected(2)
        assertEquals(
            "Bab dua", vm.uiState.value.translatedChapterTitle
        )
        gate.complete("Bab satu basi")
        assertEquals(
            "Bab dua", vm.uiState.value.translatedChapterTitle
        )
    }

    @Test
    fun autoAppendChainsChaptersAndStopsAtEnd() {
        val fake = Fake()
        fake.exactNovel = novel(chapterCount = 3)
        val vm = entered(fake)
        vm.onStreamReady()
        assertEquals(
            listOf(2),
            vm.uiState.value.appendedChapters.map {
                it.chapter.number
            }
        )
        // Initial trigger does not append a second time.
        vm.onStreamReady()
        assertEquals(1, vm.uiState.value.appendedChapters.size)
        vm.onNearEndOfStream()
        assertEquals(
            listOf(2, 3),
            vm.uiState.value.appendedChapters.map {
                it.chapter.number
            }
        )
        vm.onNearEndOfStream()
        assertEquals(2, vm.uiState.value.appendedChapters.size)
        assertFalse(vm.uiState.value.isAppendingNext)
    }

    @Test
    fun autoAppendOffOrLoadingDoesNothing() {
        val fake = Fake()
        fake.exactNovel = novel()
        fake.appSettings =
            AppSettings(autoNextChapterScroll = false)
        val vm = entered(fake)
        vm.onStreamReady()
        vm.onNearEndOfStream()
        assertTrue(vm.uiState.value.appendedChapters.isEmpty())
        assertEquals(1, fake.contentCalls.size)
    }

    @Test
    fun staleAppendDroppedOnChapterChange() {
        val fake = Fake()
        fake.exactNovel = novel(chapterCount = 5)
        val gate = CompletableDeferred<String?>()
        fake.contentHandler = { chapter, _ ->
            if (chapter.number == 2) {
                withContext(NonCancellable) { gate.await() }
            } else {
                "Isi chapter ${chapter.number}"
            }
        }
        val vm = entered(fake)
        vm.onStreamReady()
        assertTrue(vm.uiState.value.isAppendingNext)
        vm.onChapterSelected(4)
        assertFalse(vm.uiState.value.isAppendingNext)
        gate.complete("Isi chapter 2 basi")
        assertTrue(vm.uiState.value.appendedChapters.isEmpty())
        assertEquals(4, vm.uiState.value.currentChapterNumber)
    }

    @Test
    fun appendFailureCanRetryOnNearEnd() {
        val fake = Fake()
        fake.exactNovel = novel()
        var appendAttempts = 0
        fake.contentHandler = { chapter, _ ->
            if (chapter.number == 2) {
                appendAttempts++
                if (appendAttempts == 1) {
                    throw IllegalStateException("net")
                }
            }
            "Isi chapter ${chapter.number}"
        }
        val vm = entered(fake)
        vm.onStreamReady()
        assertTrue(vm.uiState.value.appendedChapters.isEmpty())
        assertFalse(vm.uiState.value.isAppendingNext)
        vm.onNearEndOfStream()
        assertEquals(
            listOf(2),
            vm.uiState.value.appendedChapters.map {
                it.chapter.number
            }
        )
    }

    @Test
    fun appendedParagraphsUseRulesFromAppendTime() {
        val fake = Fake()
        fake.exactNovel = novel()
        fake.wordRules = listOf(
            WordReplaceRule("chapter", "bab")
        )
        val vm = entered(fake)
        vm.onStreamReady()
        assertEquals(
            "Isi bab 2",
            vm.uiState.value.appendedChapters[0].paragraphs[0]
        )
    }

    @Test
    fun visibleAndFinishedProgressRules() {
        val fake = Fake()
        fake.exactNovel = novel(chapterCount = 3)
        val vm = entered(fake)
        fake.progress.clear()
        vm.onVisibleChapterChanged(1)
        assertTrue(fake.progress.isEmpty())
        vm.onVisibleChapterChanged(2)
        assertEquals(
            listOf(Triple("a", 2, false)), fake.progress
        )
        vm.onChapterProgressChanged(2, 100)
        assertEquals(1, fake.progress.size)
        vm.onChapterProgressChanged(3, 99)
        assertEquals(1, fake.progress.size)
        vm.onChapterProgressChanged(3, 100)
        assertEquals(Triple("a", 3, true), fake.progress.last())

        val fake2 = Fake()
        fake2.exactNovel = novel(chapterCount = 3)
        fake2.hasMoreChapters = true
        val vm2 = entered(fake2, initialChapter = 3)
        fake2.progress.clear()
        vm2.onChapterProgressChanged(3, 100)
        assertTrue(fake2.progress.isEmpty())
    }

    @Test
    fun downloadGuardsAndReloadsOnCompletion() {
        val fake = Fake()
        fake.exactNovel = novel()
        fake.downloaded = setOf(1)
        val vm = entered(fake)
        vm.onDownloadCurrentChapterClick()
        assertTrue(fake.downloads.isEmpty())

        fake.downloaded = emptySet()
        fake.downloading = setOf(1)
        fake.changes.tryEmit(Unit)
        vm.onDownloadCurrentChapterClick()
        assertTrue(fake.downloads.isEmpty())

        fake.downloading = emptySet()
        fake.changes.tryEmit(Unit)
        val loadsBefore = fake.loadDataCount
        vm.onDownloadCurrentChapterClick()
        assertEquals(listOf(1), fake.downloads)
        assertTrue(fake.loadDataCount > loadsBefore)
    }

    @Test
    fun twoDownloadsDoNotCancelEachOther() {
        val fake = Fake()
        fake.exactNovel = novel()
        val gates = mutableMapOf<Int, CompletableDeferred<Boolean>>()
        val cancelled = mutableListOf<Int>()
        fake.downloadHandler = { chapter ->
            val gate = CompletableDeferred<Boolean>()
            gates[chapter.number] = gate
            try {
                gate.await()
            } catch (e: CancellationException) {
                cancelled += chapter.number
                throw e
            }
        }
        val vm = entered(fake)
        vm.onDownloadCurrentChapterClick()
        // Move to chapter 2 and download it too: the first
        // download must keep running, as before the migration.
        vm.onChapterSelected(2)
        vm.onDownloadCurrentChapterClick()
        assertEquals(listOf(1, 2), fake.downloads)
        assertTrue(cancelled.isEmpty())
        gates.getValue(1).complete(true)
        gates.getValue(2).complete(true)
        assertTrue(cancelled.isEmpty())
    }

    @Test
    fun leaveClearsChapterTextAndAppendChain() {
        val fake = Fake()
        fake.exactNovel = novel()
        val vm = entered(fake)
        assertTrue(vm.uiState.value.chapterText != null)
        assertTrue(vm.uiState.value.loadFinished)
        vm.onLeave()
        assertEquals(null, vm.uiState.value.chapterText)
        assertTrue(vm.uiState.value.appendedChapters.isEmpty())
        // Revisit first frame, before onEntry runs: loading,
        // not an empty error state, and restore cannot be
        // spent with no paragraphs on screen.
        assertTrue(vm.uiState.value.isLoadingContent)
        assertFalse(vm.uiState.value.loadFinished)
        assertFalse(vm.uiState.value.loadError)
        assertFalse(
            shouldRestoreScroll(
                false, ReaderScrollPosition(1, 7, 42), 1,
                paragraphCount = 0,
                loadFinished = vm.uiState.value.loadFinished
            )
        )
        // Re-entry reloads; loadFinished only after the
        // content actually lands.
        val gate = CompletableDeferred<String?>()
        fake.contentHandler = { _, _ -> gate.await() }
        vm.onEntry()
        assertTrue(vm.uiState.value.isLoadingContent)
        assertFalse(vm.uiState.value.loadFinished)
        gate.complete("Isi chapter 1")
        assertEquals("Isi chapter 1", vm.uiState.value.chapterText)
        assertFalse(vm.uiState.value.isLoadingContent)
        assertTrue(vm.uiState.value.loadFinished)
    }

    @Test
    fun translationNoticeDoesNotRideIntoNextVisitOrChapter() {
        val fake = Fake()
        fake.exactNovel = novel()
        fake.notice = "Model VoxNexus belum terpasang"
        val vm = entered(fake)
        assertEquals(
            "Model VoxNexus belum terpasang",
            vm.uiState.value.translationNotice
        )
        // Leaving drops the banner with the chapter text.
        vm.onLeave()
        assertEquals(null, vm.uiState.value.translationNotice)
        // Re-entry while the load is still gated: no stale
        // banner over the loading chapter.
        val gate = CompletableDeferred<String?>()
        fake.contentHandler = { _, _ -> gate.await() }
        fake.notice = null
        vm.onEntry()
        assertEquals(null, vm.uiState.value.translationNotice)
        gate.complete("Isi chapter 1")
        assertEquals(null, vm.uiState.value.translationNotice)
    }

    @Test
    fun scrollRestoreOncePerChapter() {
        val saved = ReaderScrollPosition(1, 7, 42)
        // Short partial, load not finished: wait, even though
        // the loading UI flag is already off in production.
        assertFalse(
            shouldRestoreScroll(false, saved, 1, 3, false)
        )
        // Enough paragraphs mid-stream: restore.
        assertTrue(
            shouldRestoreScroll(false, saved, 1, 20, false)
        )
        // Already restored: later partials never yank again.
        assertFalse(
            shouldRestoreScroll(true, saved, 1, 40, true)
        )
        // Load finished with fewer paragraphs: restore clamped.
        assertTrue(
            shouldRestoreScroll(false, saved, 1, 3, true)
        )
        // No paragraphs yet: never, finished or not.
        assertFalse(
            shouldRestoreScroll(false, saved, 1, 0, true)
        )
        assertFalse(
            shouldRestoreScroll(false, saved, 1, 0, false)
        )
        // Other chapter / zero position: never.
        assertFalse(
            shouldRestoreScroll(false, saved, 2, 20, true)
        )
        assertFalse(
            shouldRestoreScroll(
                false, ReaderScrollPosition(1, 0, 0), 1, 20, true
            )
        )
    }

    @Test
    fun collectorReloadUpdatesDataAndFont() {
        val fake = Fake()
        fake.exactNovel = novel()
        val vm = entered(fake)
        val fontsBefore = fake.customFontCount
        fake.appSettings = AppSettings(
            readerFontStyle = "CUSTOM",
            customFontPath = "/tmp/font.ttf",
            keepScreenOn = false
        )
        fake.downloaded = setOf(2)
        fake.isLoadingChapters = true
        fake.changes.tryEmit(Unit)
        val state = vm.uiState.value
        assertFalse(state.data.appSettings.keepScreenOn)
        assertEquals(setOf(2), state.data.downloadedChapters)
        assertTrue(state.data.isLoadingChapters)
        assertEquals(fontsBefore + 1, fake.customFontCount)
        // Same font key: no reload of the font file.
        fake.changes.tryEmit(Unit)
        assertEquals(fontsBefore + 1, fake.customFontCount)
    }

    @Test
    fun prefsEventsSaveAndRespectBounds() {
        val fake = Fake()
        fake.exactNovel = novel()
        fake.prefs = ReaderPrefs(
            themeName = "ANEH", fontSizeSp = 13
        )
        val vm = entered(fake)
        assertEquals("DARK", vm.uiState.value.themeName)
        vm.onFontSizeDecrease()
        assertEquals(13, vm.uiState.value.fontSizeSp)
        assertTrue(fake.savedPrefs.isEmpty())
        vm.onFontSizeIncrease()
        assertEquals(14, vm.uiState.value.fontSizeSp)
        vm.onThemeSelected("SEPIA")
        vm.onSerifFontSelected(true)
        vm.onLineHeightSelected(2.0f)
        val last = fake.savedPrefs.last()
        assertEquals("SEPIA", last.themeName)
        assertEquals(14, last.fontSizeSp)
        assertTrue(last.useSerifFont)
        assertEquals(2.0f, last.lineHeightMultiplier)

        fake.prefs = ReaderPrefs(fontSizeSp = 24)
        val vm2 = entered(fake)
        vm2.onFontSizeIncrease()
        assertEquals(24, vm2.uiState.value.fontSizeSp)
    }

    @Test
    fun wordRulesAddReplaceRemoveAndPersist() {
        val fake = Fake()
        fake.exactNovel = novel()
        val vm = entered(fake)
        vm.onWordReplaceDialogShown()
        vm.onWordFromChange("  Dragon ")
        vm.onWordToChange(" Naga ")
        vm.onWordWholeWordChange(false)
        vm.onAddWordRuleClick()
        assertEquals(
            listOf(WordReplaceRule("Dragon", "Naga", false)),
            vm.uiState.value.wordRules
        )
        assertEquals("", vm.uiState.value.wordFrom)
        // Same source replaces, case-insensitively.
        vm.onWordFromChange("dragon")
        vm.onWordToChange("Naga Api")
        vm.onAddWordRuleClick()
        assertEquals(
            listOf(WordReplaceRule("dragon", "Naga Api", false)),
            vm.uiState.value.wordRules
        )
        // Blank fields do nothing.
        vm.onAddWordRuleClick()
        assertEquals(1, vm.uiState.value.wordRules.size)
        vm.onRemoveWordRuleClick(0)
        assertTrue(vm.uiState.value.wordRules.isEmpty())
        assertEquals(3, fake.savedWordRules.size)
        // Reopening the dialog resets the fields.
        vm.onWordFromChange("x")
        vm.onWordReplaceDialogDismissed()
        vm.onWordReplaceDialogShown()
        assertEquals("", vm.uiState.value.wordFrom)
        assertTrue(vm.uiState.value.wordWholeWordOnly)
    }

    @Test
    fun scrollSaveGuardedByParagraphChapterAndSurvivesLeave() {
        val fake = Fake()
        fake.exactNovel = novel()
        fake.scroll = ReaderScrollPosition(1, 7, 42)
        val vm = entered(fake)
        assertEquals(
            ReaderScrollPosition(1, 7, 42),
            vm.savedScrollPosition()
        )
        vm.onScrollPositionChanged(2, 3, 0)
        assertTrue(fake.savedScrolls.isEmpty())
        vm.onScrollPositionChanged(1, 9, 10)
        assertEquals(
            listOf(ReaderScrollPosition(1, 9, 10)),
            fake.savedScrolls
        )
        // Dispose save may run after onLeave.
        vm.onLeave()
        vm.onScrollPositionChanged(1, 11, 0)
        assertEquals(
            ReaderScrollPosition(1, 11, 0),
            fake.savedScrolls.last()
        )
        assertEquals(
            ReaderScrollPosition(1, 11, 0),
            vm.savedScrollPosition()
        )
    }

    @Test
    fun zeroSaveBeforeRestoreDoesNotOverwriteSavedScroll() {
        val fake = Fake()
        fake.exactNovel = novel()
        fake.scroll = ReaderScrollPosition(1, 40, 0)
        val gate = CompletableDeferred<String?>()
        fake.contentHandler = { _, onPartial ->
            onPartial?.invoke("Sebagian terjemahan")
            gate.await()
        }
        val vm = entered(fake)
        // Short partial on screen, restore still waiting for
        // the final text: the debounced initial (0, 0) save
        // emission (and a dispose save in the same state)
        // must not overwrite the restore target.
        assertFalse(vm.uiState.value.loadFinished)
        vm.onScrollPositionChanged(1, 0, 0)
        assertTrue(fake.savedScrolls.isEmpty())
        assertEquals(
            ReaderScrollPosition(1, 40, 0),
            vm.savedScrollPosition()
        )
        gate.complete(
            (1..50).joinToString("\n\n") { "Paragraf $it" }
        )
        assertTrue(vm.uiState.value.loadFinished)
        assertTrue(
            shouldRestoreScroll(
                false, vm.savedScrollPosition(), 1,
                paragraphCount = 50,
                loadFinished = vm.uiState.value.loadFinished
            )
        )
        // Once the restore lands, scrolling back to the top
        // saves normally again.
        vm.onScrollRestored()
        vm.onScrollPositionChanged(1, 0, 0)
        assertEquals(
            listOf(ReaderScrollPosition(1, 0, 0)),
            fake.savedScrolls
        )
    }

    @Test
    fun fullscreenBackAndDialogState() {
        val fake = Fake()
        fake.exactNovel = novel()
        fake.appSettings = AppSettings(fullscreenReader = false)
        val vm = entered(fake)
        assertFalse(vm.uiState.value.isFullscreen)
        assertFalse(vm.onBackPressed())
        vm.onToggleFullscreen()
        assertTrue(vm.uiState.value.isFullscreen)
        assertTrue(vm.onBackPressed())
        assertFalse(vm.uiState.value.isFullscreen)
        vm.onFullscreenChange(true)
        assertTrue(vm.uiState.value.isFullscreen)
        vm.onSettingsDialogShown()
        assertTrue(vm.uiState.value.showSettingsDialog)
        vm.onLeave()
        assertFalse(vm.uiState.value.showSettingsDialog)
    }

    @Test
    fun pureHelpers() {
        assertEquals(
            listOf("Satu", "Dua"),
            splitParagraphs(" Satu \n\n\nDua \n")
        )
        assertEquals(emptyList<String>(), splitParagraphs(null))
        val rules = listOf(WordReplaceRule("dragon", "naga"))
        assertEquals(
            "Naga dan naga dan NAGA",
            applyWordReplacements("Dragon dan dragon dan DRAGON", rules)
        )
        assertEquals(
            "dragons",
            applyWordReplacements("dragons", rules)
        )
        val chapters = listOf(
            ChapterItem(1, "Awal"),
            ChapterItem(12, "Pertengahan")
        )
        assertEquals(
            listOf(chapters[1]),
            filterReaderChapters(chapters, "12")
        )
        assertEquals(
            chapters, filterReaderChapters(chapters, " ")
        )
        assertEquals(1, readerChapterIndex(chapters, 12))
        // Stored number past the readable list resumes at the
        // nearest readable chapter, not back at chapter 1.
        assertEquals(1, readerChapterIndex(chapters, 99))
        assertEquals(0, readerChapterIndex(chapters, 0))
        assertEquals("DARK", normalizeReaderThemeName("ANEH"))
        assertEquals("SEPIA", normalizeReaderThemeName("SEPIA"))
    }
}
