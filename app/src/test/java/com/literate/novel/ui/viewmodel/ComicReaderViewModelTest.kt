package com.literate.novel.ui.viewmodel

import com.literate.novel.data.AppSettings
import com.literate.novel.data.ComicChapter
import com.literate.novel.data.ComicItem
import com.literate.novel.data.ComicType
import com.literate.novel.data.ReaderScrollPosition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ComicReaderViewModelTest {

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val chapters = listOf(
        ComicChapter(50, "Chapter 50", "p50"),
        ComicChapter(51, "Chapter 51", "p51"),
        ComicChapter(53, "Chapter 53", "p53")
    )
    private val comic = ComicItem(
        id = "c1", title = "Komik", type = ComicType.MANGA, path = "c1",
        coverUrl = "", status = "Ongoing", genres = emptyList(),
        chapters = chapters
    )

    private class Fake {
        val savedScroll = mutableListOf<ReaderScrollPosition>()
        val savedProgress = mutableListOf<Triple<Int, Int, Boolean>>()
        var fetchCount = 0
    }

    private fun viewModel(
        fake: Fake = Fake(),
        initialChapter: Int = 50,
        isPosition: Boolean = false,
        pages: (ComicChapter) -> List<String> = { listOf("u1", "u2") }
    ): ComicReaderViewModel {
        val data = MutableStateFlow(
            ComicReaderData(
                comic = comic,
                appSettings = AppSettings(fullscreenReader = false)
            )
        )
        return ComicReaderViewModel(
            comicId = "c1",
            initialChapterNumber = initialChapter,
            initialChapterIsPosition = isPosition,
            readerChanges = data,
            loadDetail = { comic },
            getComic = { comic },
            resolveChapter = { list, number ->
                list.firstOrNull { it.number == number } ?: list.firstOrNull()
            },
            resolveResume = { list, position -> list.getOrNull(position - 1) },
            fetchPages = { _, chapter ->
                fake.fetchCount++
                pages(chapter)
            },
            loadSavedScroll = { null },
            saveScroll = { _, position -> fake.savedScroll += position },
            saveProgress = { _, chapter, total, finished ->
                fake.savedProgress += Triple(chapter, total, finished)
            },
            downloadChapter = {},
            cancelDownload = {}
        )
    }

    @Test
    fun `entry loads pages and fullscreen follows the setting`() {
        val vm = viewModel()
        vm.onEntry()
        val state = vm.uiState.value
        assertFalse(state.isLoadingPages)
        assertFalse(state.loadError)
        assertEquals(2, state.streamEntries.size)
        assertEquals(setOf(50), state.loadedChapterNumbers)
        assertFalse(state.isFullscreen)
    }

    @Test
    fun `empty pages are a load error and retry reloads`() {
        val fake = Fake()
        var pages = emptyList<String>()
        val vm = viewModel(fake, pages = { pages })
        vm.onEntry()
        assertTrue(vm.uiState.value.loadError)
        pages = listOf("u1")
        vm.onRetry()
        assertFalse(vm.uiState.value.loadError)
        assertEquals(1, vm.uiState.value.streamEntries.size)
        assertEquals(2, fake.fetchCount)
    }

    @Test
    fun `resume position resolves by position not identity`() {
        val vm = viewModel(initialChapter = 2, isPosition = true)
        vm.onEntry()
        // Position 2 of [50, 51, 53] is chapter 51.
        assertEquals(
            51, vm.uiState.value.streamEntries.first().chapterNumber
        )
        // State holds the resolved identity, not position 2.
        assertEquals(51, vm.uiState.value.currentChapterNumber)
    }

    @Test
    fun `selection after failed resume load opens selected chapter`() {
        var pages = emptyList<String>()
        val vm = viewModel(
            initialChapter = 2,
            isPosition = true,
            pages = { pages }
        )
        vm.onEntry()
        assertTrue(vm.uiState.value.loadError)
        pages = listOf("u1")
        vm.onChapterSelected(53)
        assertEquals(53, vm.uiState.value.currentChapterNumber)
        assertEquals(
            53, vm.uiState.value.streamEntries.first().chapterNumber
        )
    }

    @Test
    fun `chapter selection reloads and closes the dialog`() {
        val vm = viewModel()
        vm.onEntry()
        vm.onChapterListShown()
        assertTrue(vm.uiState.value.showChapterListDialog)
        vm.onChapterSelected(53)
        val state = vm.uiState.value
        assertEquals(53, state.currentChapterNumber)
        assertFalse(state.showChapterListDialog)
        assertEquals(53, state.streamEntries.first().chapterNumber)
    }

    @Test
    fun `near end appends next chapter once with a bridge`() {
        val vm = viewModel()
        vm.onEntry()
        vm.onLastVisibleChanged(lastVisibleIndex = 1)
        val state = vm.uiState.value
        // 2 pages + bridge + 2 pages.
        assertEquals(5, state.streamEntries.size)
        assertTrue(state.streamEntries[2] is ComicStreamEntry.Bridge)
        assertEquals(setOf(50, 51), state.loadedChapterNumbers)
        assertFalse(state.isAppendingNext)
    }

    @Test
    fun `save progress is chapter relative and last by position`() {
        val fake = Fake()
        val vm = viewModel(fake)
        vm.onEntry()
        vm.onSaveProgress(
            activeChapterNumber = 50,
            firstVisibleIndex = 1,
            firstVisibleScrollOffset = 40,
            lastVisibleIndex = 1
        )
        assertEquals(
            ReaderScrollPosition(50, 1, 40), fake.savedScroll.single()
        )
        // Chapter 50 is first of three, never finished.
        assertEquals(Triple(50, 3, false), fake.savedProgress.single())
    }


    @Test
    fun `progress fraction spans the active chapter only`() {
        val entries = listOf(
            ComicStreamEntry.Page(50, "Chapter 50", "a", 0),
            ComicStreamEntry.Page(50, "Chapter 50", "b", 1),
            ComicStreamEntry.Bridge(51, "Chapter 51"),
            ComicStreamEntry.Page(51, "Chapter 51", "c", 0)
        )
        assertEquals(
            0f,
            comicProgressFraction(entries, 50, 0, 0, 0, 4),
            0.001f
        )
        assertEquals(
            1f,
            comicProgressFraction(entries, 50, 1, 10, 1, 4),
            0.001f
        )
        assertEquals(
            0f,
            comicProgressFraction(emptyList(), 50, 0, 0, 0, 0),
            0.001f
        )
        // Scrolled halfway through the first tall page: index
        // unchanged, offset carries the progress (QA 30 Dec).
        assertEquals(
            0.5f,
            comicProgressFraction(entries, 50, 0, 500, 0, 4, 1000),
            0.001f
        )
        // Bottom reached with an earlier row still first visible.
        assertEquals(
            1f,
            comicProgressFraction(
                entries, 50, 0, 400, 1, 4,
                firstVisibleItemSize = 1000,
                lastVisibleItemBottom = 1200,
                viewportEndOffset = 1280
            ),
            0.001f
        )
        // Appended next chapter visible past the active end:
        // still 100% even though the later row's bottom is
        // below the viewport (PR #145 review).
        assertEquals(
            1f,
            comicProgressFraction(
                entries, 50, 0, 400, 3, 4,
                firstVisibleItemSize = 1000,
                lastVisibleItemBottom = 1330,
                viewportEndOffset = 1280
            ),
            0.001f
        )
        // Whole chapter fits one screen at open: not yet 100%.
        assertEquals(
            0f,
            comicProgressFraction(
                entries, 50, 0, 0, 1, 4,
                firstVisibleItemSize = 600,
                lastVisibleItemBottom = 1200,
                viewportEndOffset = 1280
            ),
            0.001f
        )
    }
}
