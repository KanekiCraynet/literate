package com.literate.novel.ui.viewmodel

import com.literate.novel.data.ChapterItem
import com.literate.novel.data.Novel
import com.literate.novel.data.ReadingProgress
import com.literate.novel.data.ReviewItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DetailNovelViewModelTest {

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun novel(
        id: String,
        synopsis: String = "Sinopsis $id",
        chapters: Int = 3,
        progress: ReadingProgress? = null
    ) = Novel(
        id = id,
        title = "Novel $id",
        coverUrl = "",
        rating = 0.0,
        totalVotes = 0,
        status = "Ongoing",
        chapters = chapters,
        genres = listOf("Fantasi", "indonesia", "Fantasi", "Aksi"),
        author = "",
        originalLanguage = "ID",
        releaseYear = 2026,
        synopsis = synopsis,
        chaptersList = (1..chapters).map {
            ChapterItem(number = it, title = "Chapter $it")
        },
        reviews = listOf(
            ReviewItem(
                id = "r1", userName = "A", stars = 5f,
                content = "bagus", isSpoiler = true
            )
        ),
        readingProgress = progress
    )

    private fun data(id: String = "a") = buildDetailNovelData(
        requestedId = id,
        novel = novel(id),
        catalogue = listOf(novel("a"), novel("b"), novel("c")),
        normalizeGenre = {
            when (it.lowercase()) {
                "fantasi" -> "Fantasy"
                "aksi" -> "Action"
                "indonesia" -> ""
                else -> it
            }
        },
        isLoadingChapters = false,
        hasMoreChapters = true,
        downloadedChapters = setOf(1),
        downloadingChapters = setOf(2)
    )

    private fun viewModel(
        id: String = "a",
        load: (String) -> DetailNovelData? = { data(it) },
        chapterLoads: MutableList<Pair<String, Boolean>> =
            mutableListOf(),
        helpful: MutableList<Pair<String, String>> = mutableListOf(),
        downloads: MutableList<Int> = mutableListOf(),
        cancels: MutableList<Int> = mutableListOf(),
        downloadOk: Boolean = true,
        download: (suspend (String, ChapterItem) -> Boolean)? = null,
        cached: String? = null,
        translate: suspend (String, String) -> String =
            { _, _ -> "terjemahan" },
        changes: (String) -> Flow<Unit> = { emptyFlow() }
    ) = DetailNovelViewModel(
        novelId = id,
        loadDetail = load,
        loadChapters = { nid, next ->
            chapterLoads += nid to next
            true
        },
        toggleReviewHelpful = { nid, rid -> helpful += nid to rid },
        downloadChapter = download ?: { _, chapter ->
            downloads += chapter.number
            downloadOk
        },
        cancelDownload = { _, chapterNumber ->
            cancels += chapterNumber
        },
        cachedSynopsisTranslation = { cached },
        translateSynopsis = { text, cacheKey ->
            val out = translate(text, cacheKey)
            com.literate.novel.data.AutoTranslator.Translated(
                out,
                complete = out.isNotBlank() &&
                    out.trim() != text.trim()
            )
        },
        detailChanges = changes
    )

    private fun englishViewModel(
        english: Novel,
        changes: MutableSharedFlow<Unit>,
        translate: suspend (String, String) -> String
    ) = viewModel(
        load = {
            buildDetailNovelData(
                requestedId = it, novel = english,
                catalogue = listOf(english),
                normalizeGenre = { g -> g },
                isLoadingChapters = false,
                hasMoreChapters = false,
                downloadedChapters = emptySet(),
                downloadingChapters = emptySet()
            )
        },
        translate = translate,
        changes = { changes }
    )

    @Test
    fun `builder falls back to first catalogue novel`() {
        val built = buildDetailNovelData(
            requestedId = "unknown",
            novel = null,
            catalogue = listOf(novel("a"), novel("b")),
            normalizeGenre = { it },
            isLoadingChapters = false,
            hasMoreChapters = false,
            downloadedChapters = emptySet(),
            downloadingChapters = emptySet()
        )
        assertEquals("a", built?.novel?.id)
        assertEquals(listOf("b"), built?.relatedNovels?.map { it.id })
    }

    @Test
    fun `builder null when catalogue empty`() {
        assertNull(
            buildDetailNovelData(
                requestedId = "x", novel = null,
                catalogue = emptyList(), normalizeGenre = { it },
                isLoadingChapters = false, hasMoreChapters = false,
                downloadedChapters = emptySet(),
                downloadingChapters = emptySet()
            )
        )
    }

    @Test
    fun `genre label normalised deduped capped`() {
        assertEquals("Fantasy · Action", data()?.genreLabel)
    }

    @Test
    fun `chapter filter and display limits`() {
        val chapters = (1..50).map {
            ChapterItem(number = it, title = "Bab $it")
        }
        assertEquals(50, filterChapters(chapters, "").size)
        assertEquals(
            listOf(12),
            filterChapters(chapters, "bab 12").map { it.number }
        )
        assertEquals(
            20, displayedChapters(chapters, "", 20).size
        )
        assertEquals(
            40, displayedChapters(chapters, "bab", 20).size
        )
    }

    @Test
    fun `resume chapter uses progress only when present`() {
        assertEquals(
            2,
            resumeChapterNumber(
                novel("a", progress = ReadingProgress(2, 3, "x"))
            )
        )
        assertEquals(
            1,
            resumeChapterNumber(
                novel("a", progress = ReadingProgress(9, 3, "x"))
            )
        )
        assertEquals(1, resumeChapterNumber(novel("a")))
    }

    @Test
    fun `entry reloads and requests chapters once`() {
        val loads = mutableListOf<Pair<String, Boolean>>()
        val changes = MutableSharedFlow<Unit>(replay = 1)
        changes.tryEmit(Unit)
        val vm = viewModel(
            chapterLoads = loads, changes = { changes }
        )
        vm.onEntry()
        changes.tryEmit(Unit)
        assertEquals(listOf("a" to false), loads)
        assertEquals("a", vm.uiState.value.data?.novel?.id)
    }

    @Test
    fun `leave cancels collector and resets transient state`() {
        val changes = MutableSharedFlow<Unit>(replay = 1)
        changes.tryEmit(Unit)
        var loadCount = 0
        val vm = viewModel(
            load = { loadCount++; data(it) },
            changes = { changes }
        )
        vm.onEntry()
        vm.onAllChaptersDialogShown()
        vm.onInlineChapterQueryChange("12")
        vm.onSynopsisExpandedToggle()
        vm.onLeave()
        val state = vm.uiState.value
        assertFalse(state.showAllChaptersDialog)
        assertEquals("", state.inlineChapterQuery)
        assertFalse(state.isSynopsisExpanded)
        val before = loadCount
        changes.tryEmit(Unit)
        assertEquals(before, loadCount)
    }

    @Test
    fun `different novel viewmodels never share state`() {
        // The screen keys the ViewModel per novel id; two instances
        // must hold their own novel and transient state so the
        // AnimatedContent transition cannot cross-render.
        val a = viewModel(id = "a")
        val b = viewModel(id = "b")
        a.onInlineChapterQueryChange("3")
        assertEquals("a", a.uiState.value.data?.novel?.id)
        assertEquals("b", b.uiState.value.data?.novel?.id)
        assertEquals("", b.uiState.value.inlineChapterQuery)
    }

    @Test
    fun `novel appearing after empty catalogue loads chapters`() {
        val loads = mutableListOf<Pair<String, Boolean>>()
        val changes = MutableSharedFlow<Unit>(replay = 1)
        changes.tryEmit(Unit)
        var available = false
        val vm = viewModel(
            load = { if (available) data(it) else null },
            chapterLoads = loads,
            changes = { changes }
        )
        vm.onEntry()
        assertNull(vm.uiState.value.data)
        assertTrue(loads.isEmpty())
        available = true
        changes.tryEmit(Unit)
        assertEquals("a", vm.uiState.value.data?.novel?.id)
        assertEquals(listOf("a" to false), loads)
    }

    @Test
    fun `chapter list updates in place loading error retry loaded`() {
        // Realtime on the open page: loading -> error -> retry
        // -> loaded chapters all land through detailChanges
        // without leaving/re-entering (24 Dec 2026).
        val loads = mutableListOf<Pair<String, Boolean>>()
        val changes = MutableSharedFlow<Unit>(replay = 1)
        changes.tryEmit(Unit)
        var stage = data("a")!!.copy(
            novel = novel("a", chapters = 0),
            isLoadingChapters = true
        )
        val vm = viewModel(
            load = { stage },
            chapterLoads = loads,
            changes = { changes }
        )
        vm.onEntry()
        assertTrue(vm.uiState.value.data!!.isLoadingChapters)
        assertTrue(
            vm.uiState.value.data!!.novel.chaptersList.isEmpty()
        )
        stage = stage.copy(
            isLoadingChapters = false,
            chapterLoadError = "Daftar chapter gagal dimuat."
        )
        changes.tryEmit(Unit)
        assertEquals(
            "Daftar chapter gagal dimuat.",
            vm.uiState.value.data!!.chapterLoadError
        )
        vm.onRetryChapters()
        assertEquals(
            listOf("a" to false, "a" to false), loads
        )
        stage = data("a")!!.copy(
            novel = novel("a", chapters = 5),
            isLoadingChapters = false,
            chapterLoadError = null
        )
        changes.tryEmit(Unit)
        val loaded = vm.uiState.value.data!!
        assertEquals(5, loaded.novel.chaptersList.size)
        assertNull(loaded.chapterLoadError)
        assertFalse(loaded.isLoadingChapters)
    }

    @Test
    fun `load next page uses resolved novel id`() {
        val loads = mutableListOf<Pair<String, Boolean>>()
        val vm = viewModel(chapterLoads = loads)
        vm.onLoadNextChapterPage()
        assertEquals(listOf("a" to true), loads)
    }

    @Test
    fun `download skips downloaded, tap while downloading cancels`() {
        val downloads = mutableListOf<Int>()
        val cancels = mutableListOf<Int>()
        val vm = viewModel(downloads = downloads, cancels = cancels)
        vm.onEntry()
        vm.onDownloadChapter(ChapterItem(1, "Chapter 1"))
        assertTrue(downloads.isEmpty())
        assertTrue(cancels.isEmpty())
        vm.onDownloadChapter(ChapterItem(2, "Chapter 2"))
        assertEquals(listOf(2), cancels)
        assertEquals(
            "Download Chapter 2 dibatalkan",
            vm.uiState.value.message?.text
        )
        vm.onDownloadChapter(ChapterItem(3, "Chapter 3"))
        assertEquals(listOf(3), downloads)
        assertEquals(
            "Download Chapter 3 dimulai di latar belakang",
            vm.uiState.value.message?.text
        )
        val shownId = vm.uiState.value.message!!.id
        vm.onMessageShown(shownId + 1)
        assertEquals(shownId, vm.uiState.value.message?.id)
        vm.onMessageShown(shownId)
        assertNull(vm.uiState.value.message)
    }

    @Test
    fun `download failure messages`() {
        val vm = viewModel(downloadOk = false)
        vm.onEntry()
        vm.onDownloadChapter(ChapterItem(3, "Chapter 3"))
        assertEquals(
            "Gagal memulai download Chapter 3",
            vm.uiState.value.message?.text
        )
    }

    @Test
    fun `review spoiler reveals first, then helpful`() {
        val helpful = mutableListOf<Pair<String, String>>()
        val vm = viewModel(helpful = helpful)
        vm.onEntry()
        vm.onReviewClick("r1", isSpoiler = true)
        assertEquals(setOf("r1"), vm.uiState.value.revealedSpoilers)
        assertTrue(helpful.isEmpty())
        vm.onReviewClick("r1", isSpoiler = true)
        assertEquals(listOf("a" to "r1"), helpful)
        assertEquals(
            "Ditandai membantu", vm.uiState.value.message?.text
        )
    }

    @Test
    fun `synopsis translation applied once per synopsis`() {
        var translateCalls = 0
        val english = novel(
            "a",
            synopsis = "the world and his sword after that"
        ).copy(originalLanguage = "EN")
        val vm = viewModel(
            load = {
                buildDetailNovelData(
                    requestedId = it, novel = english,
                    catalogue = listOf(english),
                    normalizeGenre = { g -> g },
                    isLoadingChapters = false,
                    hasMoreChapters = false,
                    downloadedChapters = emptySet(),
                    downloadingChapters = emptySet()
                )
            },
            translate = { _, _ -> translateCalls++; "dunia" }
        )
        // Not translated until the synopsis item composes.
        assertEquals(0, translateCalls)
        assertEquals(
            "Memuat sinopsis...", vm.uiState.value.displaySynopsis
        )
        vm.onSynopsisVisible()
        assertEquals("dunia", vm.uiState.value.displaySynopsis)
        vm.onSynopsisVisible()
        assertEquals(1, translateCalls)
    }

    @Test
    fun `cached synopsis wins over loading text`() {
        val english = novel(
            "a", synopsis = "the world and his sword"
        ).copy(originalLanguage = "EN")
        assertEquals(
            "cache",
            initialDisplaySynopsis(english, "cache")
        )
        assertEquals(
            "Memuat sinopsis...",
            initialDisplaySynopsis(english, null)
        )
        assertTrue(needsSynopsisTranslation(english))
        assertFalse(needsSynopsisTranslation(novel("a")))
    }

    @Test
    fun `download finishing after leave posts no stale message`() {
        val gate = CompletableDeferred<Boolean>()
        val vm = viewModel(download = { _, _ -> gate.await() })
        vm.onEntry()
        vm.onDownloadChapter(ChapterItem(3, "Chapter 3"))
        vm.onLeave()
        gate.complete(true)
        assertNull(vm.uiState.value.message)
        vm.onEntry()
        assertNull(vm.uiState.value.message)
    }

    @Test
    fun `synopsis failure retries on next visibility`() {
        var translateCalls = 0
        val english = novel(
            "a", synopsis = "the world and his sword after that"
        ).copy(originalLanguage = "EN")
        val changes = MutableSharedFlow<Unit>(replay = 1)
        changes.tryEmit(Unit)
        val vm = viewModel(
            load = {
                buildDetailNovelData(
                    requestedId = it, novel = english,
                    catalogue = listOf(english),
                    normalizeGenre = { g -> g },
                    isLoadingChapters = false,
                    hasMoreChapters = false,
                    downloadedChapters = emptySet(),
                    downloadingChapters = emptySet()
                )
            },
            translate = { _, _ ->
                translateCalls++
                if (translateCalls <= 2) "" else "dunia"
            },
            changes = { changes }
        )
        vm.onEntry()
        vm.onSynopsisVisible()
        assertEquals(english.synopsis, vm.uiState.value.displaySynopsis)
        assertTrue(vm.uiState.value.synopsisNotice != null)
        // Reload while still visible does not hammer a failure.
        changes.tryEmit(Unit)
        assertEquals(1, translateCalls)
        // Retry on fresh visibility fails again over the raw
        // text already shown: the notice must survive.
        vm.onSynopsisVisible()
        assertEquals(2, translateCalls)
        assertEquals(english.synopsis, vm.uiState.value.displaySynopsis)
        assertTrue(vm.uiState.value.synopsisNotice != null)
        vm.onLeave()
        vm.onEntry()
        vm.onSynopsisVisible()
        assertEquals(3, translateCalls)
        assertEquals("dunia", vm.uiState.value.displaySynopsis)
        assertEquals(null, vm.uiState.value.synopsisNotice)
    }

    @Test
    fun `raw synopsis result is failure and retries`() {
        // Production shape: total failure returns the original
        // text, not blank.
        var translateCalls = 0
        val english = novel(
            "a", synopsis = "the world and his sword after that"
        ).copy(originalLanguage = "EN")
        val changes = MutableSharedFlow<Unit>(replay = 1)
        changes.tryEmit(Unit)
        val vm = englishViewModel(english, changes) { raw, _ ->
            translateCalls++
            if (translateCalls == 1) "  $raw  " else "dunia"
        }
        vm.onEntry()
        vm.onSynopsisVisible()
        assertEquals(english.synopsis, vm.uiState.value.displaySynopsis)
        changes.tryEmit(Unit)
        assertEquals(1, translateCalls)
        vm.onLeave()
        vm.onEntry()
        vm.onSynopsisVisible()
        assertEquals(2, translateCalls)
        assertEquals("dunia", vm.uiState.value.displaySynopsis)
    }

    @Test
    fun `synopsis exception retries on next visibility`() {
        var translateCalls = 0
        val english = novel(
            "a", synopsis = "the world and his sword after that"
        ).copy(originalLanguage = "EN")
        val changes = MutableSharedFlow<Unit>(replay = 1)
        changes.tryEmit(Unit)
        val vm = englishViewModel(english, changes) { _, _ ->
            translateCalls++
            if (translateCalls == 1) {
                throw IllegalStateException("offline")
            }
            "dunia"
        }
        vm.onEntry()
        vm.onSynopsisVisible()
        assertEquals(english.synopsis, vm.uiState.value.displaySynopsis)
        changes.tryEmit(Unit)
        assertEquals(1, translateCalls)
        vm.onLeave()
        vm.onEntry()
        vm.onSynopsisVisible()
        assertEquals(2, translateCalls)
        assertEquals("dunia", vm.uiState.value.displaySynopsis)
    }

    @Test
    fun `in-flight translation cancelled on leave retries next visit`() {
        // Leave while translating, return before it would have
        // finished: the next visibility must start a new attempt,
        // not wait on the abandoned one.
        var translateCalls = 0
        val gate = CompletableDeferred<String>()
        val english = novel(
            "a", synopsis = "the world and his sword after that"
        ).copy(originalLanguage = "EN")
        val changes = MutableSharedFlow<Unit>(replay = 1)
        changes.tryEmit(Unit)
        val vm = englishViewModel(english, changes) { _, _ ->
            translateCalls++
            if (translateCalls == 1) gate.await() else "dunia"
        }
        vm.onEntry()
        vm.onSynopsisVisible()
        assertEquals(1, translateCalls)
        vm.onLeave()
        vm.onEntry()
        vm.onSynopsisVisible()
        assertEquals(2, translateCalls)
        assertEquals("dunia", vm.uiState.value.displaySynopsis)
        // The abandoned attempt completing late changes nothing.
        gate.complete(english.synopsis)
        assertEquals("dunia", vm.uiState.value.displaySynopsis)
        vm.onSynopsisVisible()
        assertEquals(2, translateCalls)
    }

    @Test
    fun `non-cooperative late failure does not overwrite retry`() {
        // A translator that ignores cancellation returns raw
        // after the retry already succeeded: generation guard
        // drops it instead of marking failure over the success.
        var translateCalls = 0
        val gate = CompletableDeferred<String>()
        val english = novel(
            "a", synopsis = "the world and his sword after that"
        ).copy(originalLanguage = "EN")
        val changes = MutableSharedFlow<Unit>(replay = 1)
        changes.tryEmit(Unit)
        val vm = englishViewModel(english, changes) { raw, _ ->
            translateCalls++
            if (translateCalls == 1) {
                withContext(NonCancellable) { gate.await() }
            } else {
                "dunia"
            }
        }
        vm.onEntry()
        vm.onSynopsisVisible()
        vm.onLeave()
        vm.onEntry()
        vm.onSynopsisVisible()
        assertEquals(2, translateCalls)
        assertEquals("dunia", vm.uiState.value.displaySynopsis)
        gate.complete(english.synopsis)
        assertEquals("dunia", vm.uiState.value.displaySynopsis)
        vm.onSynopsisVisible()
        assertEquals(2, translateCalls)
    }

    @Test
    fun `multi-paragraph raw result is failure and retries`() {
        // Production total failure rejoins raw chunks: CRLF and
        // blank-line runs come back normalised, inner spacing
        // collapsed. Still the raw text, still a failure.
        var translateCalls = 0
        val english = novel(
            "a",
            synopsis = "the world and his sword\r\n\r\n\r\n" +
                "after   that from here"
        ).copy(originalLanguage = "EN")
        val changes = MutableSharedFlow<Unit>(replay = 1)
        changes.tryEmit(Unit)
        val vm = englishViewModel(english, changes) { _, _ ->
            translateCalls++
            if (translateCalls == 1) {
                "the world and his sword\n\nafter that from here"
            } else {
                "dunia"
            }
        }
        vm.onEntry()
        vm.onSynopsisVisible()
        assertEquals(english.synopsis, vm.uiState.value.displaySynopsis)
        changes.tryEmit(Unit)
        assertEquals(1, translateCalls)
        vm.onLeave()
        vm.onEntry()
        vm.onSynopsisVisible()
        assertEquals(2, translateCalls)
        assertEquals("dunia", vm.uiState.value.displaySynopsis)
    }

    @Test
    fun `synopsis change to Indonesian cancels in-flight translation`() {
        // English A still translating when the catalogue reload
        // swaps in Indonesian B, which launches nothing: A must
        // still be cancelled, or its late finish writes the
        // per-novel cache over B.
        val gate = CompletableDeferred<String>()
        var firstCancelled = false
        var current = novel(
            "a", synopsis = "the world and his sword after that"
        ).copy(originalLanguage = "EN")
        val changes = MutableSharedFlow<Unit>(replay = 1)
        changes.tryEmit(Unit)
        val vm = viewModel(
            load = {
                buildDetailNovelData(
                    requestedId = it, novel = current,
                    catalogue = listOf(current),
                    normalizeGenre = { g -> g },
                    isLoadingChapters = false,
                    hasMoreChapters = false,
                    downloadedChapters = emptySet(),
                    downloadingChapters = emptySet()
                )
            },
            translate = { _, _ ->
                try {
                    gate.await()
                } catch (e: CancellationException) {
                    firstCancelled = true
                    throw e
                }
            },
            changes = { changes }
        )
        vm.onEntry()
        vm.onSynopsisVisible()
        current = novel("a", synopsis = "Sinopsis baru")
        changes.tryEmit(Unit)
        assertTrue(firstCancelled)
        assertEquals("Sinopsis baru", vm.uiState.value.displaySynopsis)
        gate.complete("terjemahan basi")
        assertEquals("Sinopsis baru", vm.uiState.value.displaySynopsis)
    }

    @Test
    fun `synopsis change cancels in-flight translation`() {
        // English A still translating when the catalogue reload
        // swaps in English B: A is cancelled (its late finish
        // would write the per-novel cache), only B is shown.
        val gate = CompletableDeferred<String>()
        var translateCalls = 0
        var firstCancelled = false
        var current = novel(
            "a", synopsis = "the world and his sword after that"
        ).copy(originalLanguage = "EN")
        val changes = MutableSharedFlow<Unit>(replay = 1)
        changes.tryEmit(Unit)
        val vm = viewModel(
            load = {
                buildDetailNovelData(
                    requestedId = it, novel = current,
                    catalogue = listOf(current),
                    normalizeGenre = { g -> g },
                    isLoadingChapters = false,
                    hasMoreChapters = false,
                    downloadedChapters = emptySet(),
                    downloadingChapters = emptySet()
                )
            },
            translate = { _, _ ->
                translateCalls++
                if (translateCalls == 1) {
                    try {
                        gate.await()
                    } catch (e: CancellationException) {
                        firstCancelled = true
                        throw e
                    }
                } else {
                    "dunia B"
                }
            },
            changes = { changes }
        )
        vm.onEntry()
        vm.onSynopsisVisible()
        assertEquals(1, translateCalls)
        current = novel(
            "a", synopsis = "the queen and her crown after that"
        ).copy(originalLanguage = "EN")
        changes.tryEmit(Unit)
        assertTrue(firstCancelled)
        assertEquals(2, translateCalls)
        assertEquals("dunia B", vm.uiState.value.displaySynopsis)
        // A's late finish changes nothing.
        gate.complete("terjemahan A")
        assertEquals("dunia B", vm.uiState.value.displaySynopsis)
        vm.onSynopsisVisible()
        assertEquals(2, translateCalls)
    }

    @Test
    fun `overflow ignored while expanded`() {
        val vm = viewModel()
        vm.onSynopsisOverflowChange(true)
        assertTrue(vm.uiState.value.isSynopsisOverflowing)
        vm.onSynopsisExpandedToggle()
        vm.onSynopsisOverflowChange(false)
        assertTrue(vm.uiState.value.isSynopsisOverflowing)
    }
}
