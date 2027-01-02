package com.literate.novel.ui.viewmodel

import com.literate.novel.data.AppSettings
import com.literate.novel.data.BookshelfType
import com.literate.novel.data.ComicItem
import com.literate.novel.data.ComicSearchOutcome
import com.literate.novel.data.ComicType
import com.literate.novel.data.Novel
import com.literate.novel.data.ReaderPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The five screens migrated last (Beranda, Jelajah, GlobalSearch,
 * Bantuan, InformasiAkun): derivation, debounce and persistence
 * behaviour must match the pre-ViewModel screens.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RemainingViewModelsTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun novel(
        id: String,
        title: String = id,
        genres: List<String> = listOf("Fantasy"),
        status: String = "Ongoing",
        bookshelf: BookshelfType? = null
    ) = Novel(
        id = id,
        title = title,
        coverUrl = "",
        rating = 0.0,
        totalVotes = 0,
        status = status,
        chapters = 10,
        genres = genres,
        author = "Author",
        originalLanguage = "en",
        releaseYear = 2020,
        synopsis = "",
        bookshelf = bookshelf
    )

    @Test
    fun berandaDerivesSectionsLikeTheOldRemembers() {
        val reading = novel(
            "a", bookshelf = BookshelfType.CURRENTLY_READING
        )
        val lotm = novel("lotm")
        val state = buildBerandaState(
            allNovels = listOf(reading, lotm),
            remoteNovels = listOf(novel("a"), novel("remote"))
        )
        assertEquals(listOf(reading, lotm), state.featuredNovels)
        assertEquals(listOf(reading), state.readingNovels)
        assertEquals(lotm, state.spotlightNovel)
        // Remote duplicate of "a" deduped; shelf-less remote excluded.
        assertEquals(listOf(reading), state.catalogNovels)
    }

    @Test
    fun jelajahDebouncesAndSkipsOneCharQueries() {
        val loads = mutableListOf<String>()
        val catalog = MutableStateFlow(JelajahCatalogSnapshot())
        val vm = JelajahViewModel(
            loadRemoteNovels = { search, _, _, _ -> loads += search },
            catalogChanges = catalog
        )
        vm.onInitialGenre("Semua")
        dispatcher.scheduler.advanceTimeBy(101)
        dispatcher.scheduler.runCurrent()
        assertEquals(listOf(""), loads)

        vm.onSearchQueryChange("x")
        dispatcher.scheduler.advanceTimeBy(500)
        dispatcher.scheduler.runCurrent()
        assertEquals(listOf(""), loads)

        vm.onSearchQueryChange("xy")
        dispatcher.scheduler.advanceTimeBy(179)
        dispatcher.scheduler.runCurrent()
        assertEquals(listOf(""), loads)
        dispatcher.scheduler.advanceTimeBy(2)
        dispatcher.scheduler.runCurrent()
        assertEquals(listOf("", "xy"), loads)
        assertEquals("xy", vm.uiState.value.debouncedQuery)
        assertFalse(vm.uiState.value.isActionLoading)
    }

    @Test
    fun jelajahInitialGenreResetsFilterVisibilityOnce() {
        val catalog = MutableStateFlow(JelajahCatalogSnapshot())
        val vm = JelajahViewModel(
            loadRemoteNovels = { _, _, _, _ -> },
            catalogChanges = catalog
        )
        vm.onInitialGenre("Fantasy")
        assertEquals("Fantasy", vm.uiState.value.selectedGenre)
        assertTrue(vm.uiState.value.showFilters)
        vm.onFiltersToggle()
        assertFalse(vm.uiState.value.showFilters)
        // Same initial genre on re-entry must not reopen filters.
        vm.onInitialGenre("Fantasy")
        assertFalse(vm.uiState.value.showFilters)
    }

    @Test
    fun jelajahGenreFilterExcludesUnknownGenreAndStatus() {
        val fantasy = novel("1", genres = listOf("Fantasy"))
        val unknownGenre = novel("2", genres = emptyList())
        val placeholderGenre = novel("3", genres = listOf("Novel"))
        val unknownStatus = novel(
            "4", genres = listOf("Fantasy"), status = "Unknown"
        )
        val all = listOf(fantasy, unknownGenre, placeholderGenre, unknownStatus)
        assertEquals(
            listOf(fantasy, unknownStatus),
            filterJelajahLocal(all, "", "Fantasy", "Semua")
        )
        assertEquals(
            listOf(fantasy),
            filterJelajahLocal(all, "", "Fantasy", "Ongoing")
        )
        assertEquals(
            all,
            filterJelajahLocal(all, "", "Semua", "Semua")
        )
    }

    @Test
    fun jelajahCombineDedupesByNormalizedTitle() {
        val local = novel("1", title = "Solo Leveling")
        val remoteDupe = novel("2", title = "solo leveling")
        val remoteNew = novel("3", title = "Omniscient Reader")
        val combined = combineJelajahNovels(
            listOf(local), listOf(remoteDupe, remoteNew), ""
        )
        assertEquals(listOf(local, remoteNew), combined)
    }

    @Test
    fun globalSearchShortQueryClearsAndCacheServesRepeat() {
        var remoteLoads = 0
        val vm = GlobalSearchViewModel(
            localNovelPool = { listOf(novel("1", title = "Solo Leveling")) },
            remoteNovels = { emptyList() },
            loadRemoteNovels = { remoteLoads++ },
            searchComics = { ComicSearchOutcome(emptyList(), true) }
        )
        vm.onSearchInputChanged("s", "Semua")
        dispatcher.scheduler.advanceTimeBy(1000)
        dispatcher.scheduler.runCurrent()
        assertTrue(vm.uiState.value.novelResults.isEmpty())
        assertEquals(0, remoteLoads)

        vm.onSearchInputChanged("solo leveling", "Novel")
        // Instant-local scoring runs on Dispatchers.Default (real
        // threads), so poll briefly instead of only advancing time.
        repeat(50) {
            dispatcher.scheduler.advanceTimeBy(200)
            dispatcher.scheduler.runCurrent()
            if (remoteLoads == 1 && !vm.uiState.value.isSearching) {
                return@repeat
            }
            Thread.sleep(20)
        }
        assertEquals(1, remoteLoads)
        assertEquals(
            listOf("1"),
            vm.uiState.value.novelResults.map { it.id }
        )
        assertFalse(vm.uiState.value.isSearching)

        // Repeat query is served from the ViewModel cache.
        vm.onSearchInputChanged("solo leveling", "Novel")
        // Instant-local scoring runs on Dispatchers.Default (real
        // threads), so poll briefly instead of only advancing time.
        repeat(50) {
            dispatcher.scheduler.advanceTimeBy(200)
            dispatcher.scheduler.runCurrent()
            if (remoteLoads == 1 && !vm.uiState.value.isSearching) {
                return@repeat
            }
            Thread.sleep(20)
        }
        assertEquals(1, remoteLoads)
    }

    @Test
    fun globalSearchKeepsFullRankedComicCapDedupedFirst() {
        fun comic(id: String) = ComicItem(
            id = id, title = id, type = ComicType.MANGA,
            path = id, coverUrl = "", status = "Ongoing",
            genres = listOf("18+")
        )
        // 35 ranked rows, first five duplicated: dedupe
        // before taking must still surface 30 unique rows,
        // not the old 6-row truncation that hid ranked
        // R18/genre matches.
        val ranked = (1..5).map { comic("dd_$it") } +
            (1..30).map { comic("dd_$it") }
        val vm = GlobalSearchViewModel(
            localNovelPool = { emptyList() },
            remoteNovels = { emptyList() },
            loadRemoteNovels = { },
            searchComics = { ComicSearchOutcome(ranked, true) }
        )
        vm.onSearchInputChanged("18+", "Komik")
        repeat(50) {
            dispatcher.scheduler.advanceTimeBy(200)
            dispatcher.scheduler.runCurrent()
            if (!vm.uiState.value.isSearching &&
                vm.uiState.value.comicResults.isNotEmpty()
            ) return@repeat
            Thread.sleep(20)
        }
        assertEquals(
            (1..30).map { "dd_$it" },
            vm.uiState.value.comicResults.map { it.id }
        )
    }

    @Test
    fun bantuanFiltersFaqAndTogglesExpansion() {
        val vm = BantuanViewModel()
        assertEquals(0, vm.uiState.value.expandedIndex)
        vm.onFaqToggle(0)
        assertNull(vm.uiState.value.expandedIndex)
        vm.onFaqToggle(2)
        assertEquals(2, vm.uiState.value.expandedIndex)

        vm.onSearchQueryChange("terjemahan")
        val filtered = vm.uiState.value.faqItems
        assertEquals(1, filtered.size)
        assertTrue(filtered.single().first.contains("terjemahan", true))

        vm.onRefresh()
        assertEquals("", vm.uiState.value.searchQuery)
        assertEquals(0, vm.uiState.value.expandedIndex)
    }

    @Test
    fun informasiAkunPersistsTogglesPrefsAndSave() {
        val settingsFlow = MutableStateFlow(AppSettings())
        val savedSettings = mutableListOf<AppSettings>()
        val savedPrefs = mutableListOf<ReaderPrefs>()
        val vm = InformasiAkunViewModel(
            appSettingsChanges = settingsFlow,
            updateAppSettings = {
                savedSettings += it
                settingsFlow.value = it
            },
            loadReaderPrefs = { ReaderPrefs(fontSizeSp = 13) },
            saveReaderPrefs = { savedPrefs += it },
            formattedCacheSize = { "1 MB" },
            clearCache = {}
        )
        dispatcher.scheduler.runCurrent()
        vm.onAppSettingsChange { it.copy(fullscreenReader = false) }
        dispatcher.scheduler.runCurrent()
        assertFalse(vm.uiState.value.appSettings.fullscreenReader)
        assertFalse(vm.uiState.value.isSaved)

        // Font size floor is 13, as in the old dialog handler.
        vm.onFontSizeStep(-1)
        assertTrue(savedPrefs.isEmpty())
        vm.onFontSizeStep(1)
        assertEquals(14, savedPrefs.single().fontSizeSp)

        vm.onFontStyleSelected("SERIF")
        assertEquals("SERIF", savedSettings.last().readerFontStyle)
        assertTrue(savedPrefs.last().useSerifFont)
        dispatcher.scheduler.runCurrent()
        assertEquals("Serif", vm.uiState.value.fontLabel)

        vm.onSaveClick()
        assertTrue(vm.uiState.value.isSaved)
    }
}
