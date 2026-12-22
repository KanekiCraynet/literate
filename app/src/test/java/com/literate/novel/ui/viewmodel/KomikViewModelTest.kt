package com.literate.novel.ui.viewmodel

import com.literate.novel.data.ComicItem
import com.literate.novel.data.ComicType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class KomikViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    private data class LoadCall(
        val type: ComicType?,
        val query: String,
        val genre: String,
        val status: String,
        val reset: Boolean,
        val forceRefresh: Boolean
    )

    private val calls = mutableListOf<LoadCall>()
    private val catalog = MutableStateFlow(KomikCatalogSnapshot())
    private val gate = MutableStateFlow(0)

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        calls.clear()
        catalog.value = KomikCatalogSnapshot()
        gate.value = 0
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel() = KomikViewModel(
        loadCatalog = { type, query, genre, status, reset, force ->
            calls += LoadCall(type, query, genre, status, reset, force)
        },
        catalogChanges = catalog,
        gateChanges = gate
    )

    @Test
    fun `initial load runs after filter debounce`() {
        viewModel()
        dispatcher.scheduler.advanceTimeBy(99)
        dispatcher.scheduler.runCurrent()
        assertTrue(calls.isEmpty())
        dispatcher.scheduler.advanceTimeBy(1)
        dispatcher.scheduler.runCurrent()
        assertEquals(
            listOf(LoadCall(null, "", "Semua", "Semua", true, false)),
            calls
        )
    }

    @Test
    fun `one character query loads nothing, longer query debounces`() {
        val vm = viewModel()
        dispatcher.scheduler.advanceTimeBy(100)
        dispatcher.scheduler.runCurrent()
        calls.clear()

        vm.onSearchQueryChange("a")
        dispatcher.scheduler.advanceTimeBy(1_000)
        dispatcher.scheduler.runCurrent()
        assertTrue(calls.isEmpty())

        vm.onSearchQueryChange("ab")
        dispatcher.scheduler.advanceTimeBy(179)
        dispatcher.scheduler.runCurrent()
        assertTrue(calls.isEmpty())
        dispatcher.scheduler.advanceTimeBy(1)
        dispatcher.scheduler.runCurrent()
        assertEquals("ab", calls.single().query)
        assertFalse(vm.uiState.value.isActionLoading)
    }

    @Test
    fun `filter events reload with selected values`() {
        val vm = viewModel()
        dispatcher.scheduler.advanceTimeBy(100)
        dispatcher.scheduler.runCurrent()
        calls.clear()

        vm.onTypeSelected(ComicType.MANHWA)
        vm.onStatusSelected("Ongoing")
        vm.onGenreSelected("Action")
        dispatcher.scheduler.advanceTimeBy(100)
        dispatcher.scheduler.runCurrent()

        // Rapid filter changes cancel into one load, as the old
        // LaunchedEffect key change did.
        assertEquals(
            listOf(
                LoadCall(ComicType.MANHWA, "", "Action", "Ongoing", true, false)
            ),
            calls
        )

        vm.onFiltersReset()
        dispatcher.scheduler.advanceTimeBy(100)
        dispatcher.scheduler.runCurrent()
        assertEquals("Semua", calls.last().genre)
        assertEquals("Semua", calls.last().status)
    }

    @Test
    fun `refresh forces and load more appends`() {
        val vm = viewModel()
        dispatcher.scheduler.advanceTimeBy(100)
        dispatcher.scheduler.runCurrent()
        calls.clear()

        vm.onRefresh()
        dispatcher.scheduler.runCurrent()
        assertTrue(calls.single().forceRefresh)
        assertTrue(calls.single().reset)
        assertFalse(vm.uiState.value.isRefreshing)

        vm.onLoadMore()
        dispatcher.scheduler.runCurrent()
        assertFalse(calls.last().reset)
        assertFalse(calls.last().forceRefresh)
    }

    @Test
    fun `screen re-entry reloads through debounced path`() {
        val vm = viewModel()
        dispatcher.scheduler.advanceTimeBy(100)
        dispatcher.scheduler.runCurrent()
        calls.clear()

        vm.onScreenEntry()
        dispatcher.scheduler.advanceTimeBy(100)
        dispatcher.scheduler.runCurrent()
        assertEquals(
            listOf(LoadCall(null, "", "Semua", "Semua", true, false)),
            calls
        )
    }

    @Test
    fun `unchanged selection does not reschedule a load`() {
        val vm = viewModel()
        dispatcher.scheduler.advanceTimeBy(100)
        dispatcher.scheduler.runCurrent()
        calls.clear()

        vm.onTypeSelected(null)
        vm.onStatusSelected("Semua")
        vm.onGenreSelected("Semua")
        vm.onFiltersReset()
        dispatcher.scheduler.advanceTimeBy(1_000)
        dispatcher.scheduler.runCurrent()
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `load more is skipped while a reset is pending`() {
        val vm = viewModel()
        vm.onLoadMore()
        dispatcher.scheduler.runCurrent()
        assertTrue(calls.isEmpty())

        dispatcher.scheduler.advanceTimeBy(100)
        dispatcher.scheduler.runCurrent()
        assertEquals(1, calls.size)
        assertTrue(calls.single().reset)
    }

    @Test
    fun `catalog snapshot flows into ui state`() {
        val vm = viewModel()
        val comic = ComicItem(
            id = "ky_x",
            title = "X",
            type = ComicType.MANGA,
            path = "x",
            coverUrl = "",
            status = "Ongoing",
            genres = emptyList()
        )
        catalog.value = KomikCatalogSnapshot(
            comics = listOf(comic),
            isLoadingCatalog = true,
            hasMoreCatalog = false
        )
        dispatcher.scheduler.runCurrent()
        assertEquals(listOf(comic), vm.uiState.value.catalog.comics)
        assertTrue(vm.uiState.value.catalog.isLoadingCatalog)
        assertFalse(vm.uiState.value.catalog.hasMoreCatalog)
    }

    @Test
    fun `refresh supersedes a pending debounced reset`() {
        val vm = viewModel()
        vm.onRefresh()
        dispatcher.scheduler.advanceTimeBy(1_000)
        dispatcher.scheduler.runCurrent()
        // Only the forced refresh ran; the init reset was cancelled
        // instead of fetching the same catalog a second time.
        assertEquals(
            listOf(LoadCall(null, "", "Semua", "Semua", true, true)),
            calls
        )
    }

    @Test
    fun `load more is skipped while refresh or load more runs`() {
        val slowCalls = mutableListOf<LoadCall>()
        val vm = KomikViewModel(
            loadCatalog = { type, query, genre, status, reset, force ->
                slowCalls += LoadCall(type, query, genre, status, reset, force)
                delay(500)
            },
            catalogChanges = catalog,
            gateChanges = gate
        )
        dispatcher.scheduler.advanceTimeBy(100)
        dispatcher.scheduler.runCurrent()
        dispatcher.scheduler.advanceTimeBy(500)
        dispatcher.scheduler.runCurrent()
        slowCalls.clear()

        vm.onRefresh()
        dispatcher.scheduler.runCurrent()
        vm.onLoadMore()
        dispatcher.scheduler.runCurrent()
        assertEquals(1, slowCalls.size)
        assertTrue(slowCalls.single().forceRefresh)

        dispatcher.scheduler.advanceTimeBy(500)
        dispatcher.scheduler.runCurrent()
        vm.onLoadMore()
        vm.onLoadMore()
        dispatcher.scheduler.runCurrent()
        // Second load-more while the first runs is dropped, not queued.
        assertEquals(2, slowCalls.size)
        assertFalse(slowCalls.last().reset)
    }

    @Test
    fun `gate unlock while screen open reloads catalog`() {
        viewModel()
        dispatcher.scheduler.advanceTimeBy(100)
        dispatcher.scheduler.runCurrent()
        calls.clear()

        // Unlock (or lock) with the screen open: reload without
        // any manual refresh or re-entry.
        gate.value = 1
        dispatcher.scheduler.runCurrent()
        dispatcher.scheduler.advanceTimeBy(100)
        dispatcher.scheduler.runCurrent()
        assertEquals(
            listOf(LoadCall(null, "", "Semua", "Semua", true, false)),
            calls
        )
    }

    @Test
    fun `load more reveals loaded rows before fetching remote`() {
        val vm = viewModel()
        dispatcher.scheduler.advanceTimeBy(100)
        dispatcher.scheduler.runCurrent()
        calls.clear()
        val comics = (1..45).map { i ->
            ComicItem(
                id = "c$i", title = "C$i", type = ComicType.MANGA,
                path = "c$i", coverUrl = "", status = "Ongoing",
                genres = emptyList()
            )
        }
        catalog.value = KomikCatalogSnapshot(
            comics = comics, hasMoreCatalog = true
        )
        dispatcher.scheduler.runCurrent()
        assertEquals(30, vm.uiState.value.visibleLimit)

        // 45 loaded, 30 visible: reveal only, no network fetch.
        vm.onLoadMore()
        dispatcher.scheduler.runCurrent()
        assertEquals(60, vm.uiState.value.visibleLimit)
        assertTrue(calls.isEmpty())

        // Window past loaded end: next tap fetches a remote page.
        vm.onLoadMore()
        dispatcher.scheduler.runCurrent()
        assertEquals(90, vm.uiState.value.visibleLimit)
        assertEquals(1, calls.size)
        assertFalse(calls.single().reset)

        // Filter change resets the window to the first 30.
        vm.onGenreSelected("Action")
        assertEquals(30, vm.uiState.value.visibleLimit)
    }
}
