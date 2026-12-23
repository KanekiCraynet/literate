package com.literate.novel.ui.viewmodel

import com.literate.novel.data.BookshelfType
import com.literate.novel.data.LyricLine
import com.literate.novel.data.Novel
import com.literate.novel.data.ProfileMusicTrack
import com.literate.novel.data.UserProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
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
class ProfilViewModelTest {

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun novel(id: String) = Novel(
        id = id, title = "Novel $id", coverUrl = "", rating = 0.0,
        totalVotes = 0, status = "Ongoing", chapters = 10,
        genres = emptyList(), author = "", originalLanguage = "ID",
        releaseYear = 2026, synopsis = "",
        bookshelf = BookshelfType.CURRENTLY_READING
    )

    private val track = ProfileMusicTrack(
        videoId = "v1", title = "Lagu", artist = "Artis",
        thumbnailUrl = "", durationText = "3:00", durationSeconds = 180
    )

    private class Fake {
        var refreshes = 0
        var prefetches = 0
        var stops = 0
        val savedOrders = mutableListOf<List<String>>()
        val removedNovels = mutableListOf<String>()
        var music: ProfileMusicTrack? = null
        var birthDate: String? = null
        var syncedBirthDate: String? = null
    }

    private fun data(
        loggedIn: Boolean = true,
        music: ProfileMusicTrack? = null,
        orderVersion: Long = 0L
    ) = ProfilData(
        isLoggedIn = loggedIn,
        profile = UserProfile("Nama", "@nama", "a@b.c", "bio", 0, 0, 0, emptyList()),
        profileMusic = music,
        collectionOrderVersion = orderVersion,
        collectionNovels = listOf(novel("n1"), novel("n2"))
    )

    private fun viewModel(
        fake: Fake = Fake(),
        flow: MutableStateFlow<ProfilData> = MutableStateFlow(data())
    ) = ProfilViewModel(
        profileChanges = flow,
        loadCollectionOrder = { listOf("n_n2", "n_n1") },
        saveCollectionOrder = { fake.savedOrders += it },
        removeComicFromShelf = {},
        removeNovelFromShelf = { fake.removedNovels += it.id },
        refreshCollections = { fake.refreshes++ },
        prefetchMusicCatalog = { fake.prefetches++ },
        stopMusic = { fake.stops++ },
        toggleMusic = { _, _ -> },
        setProfileMusic = { fake.music = it },
        loadLyrics = { listOf(LyricLine(1f, "halo")) to 120f },
        retrySync = {},
        clearSyncError = {},
        loadBirthDate = { fake.birthDate },
        isAdult = { fake.birthDate != null },
        setBirthDate = { fake.birthDate = "2000-01-01"; true },
        syncBirthDate = { fake.syncedBirthDate = it }
    )

    @Test
    fun `active signed-in tab refreshes once and loads order`() {
        val fake = Fake()
        val vm = viewModel(fake)
        vm.onActiveTabChange(true)
        assertEquals(1, fake.refreshes)
        assertEquals(1, fake.prefetches)
        assertEquals(listOf("n_n2", "n_n1"), vm.collectionOrderKeys.toList())
        assertEquals(
            listOf("n_n2", "n_n1"),
            vm.uiState.value.orderedCollectionKeys(vm.collectionOrderKeys)
        )
    }

    @Test
    fun `guest tab never refreshes collections`() {
        val fake = Fake()
        val vm = viewModel(fake, MutableStateFlow(data(loggedIn = false)))
        vm.onActiveTabChange(true)
        assertEquals(0, fake.refreshes)
        assertEquals(0, fake.prefetches)
        assertFalse(vm.uiState.value.data.isLoggedIn)
    }

    @Test
    fun `leaving the tab exits managing and stops music on dispose`() {
        val fake = Fake()
        val vm = viewModel(fake)
        vm.onActiveTabChange(true)
        vm.onToggleManaging()
        vm.onToggleSelect("n_n1")
        assertTrue(vm.uiState.value.isManagingCollection)
        vm.onActiveTabChange(false)
        assertFalse(vm.uiState.value.isManagingCollection)
        assertTrue(vm.uiState.value.selectedCollectionKeys.isEmpty())
        vm.onLeave()
        assertEquals(1, fake.stops)
    }

    @Test
    fun `delete selected removes shelves and persists order`() {
        val fake = Fake()
        val vm = viewModel(fake)
        vm.onActiveTabChange(true)
        vm.onToggleManaging()
        vm.onToggleSelectAll(listOf("n_n2", "n_n1"))
        assertEquals(2, vm.uiState.value.selectedCollectionKeys.size)
        vm.onDeleteSelected()
        assertEquals(setOf("n1", "n2"), fake.removedNovels.toSet())
        assertEquals(listOf(emptyList<String>()), fake.savedOrders)
        assertFalse(vm.uiState.value.isManagingCollection)
    }

    @Test
    fun `profile music loads lyrics and trimmer confirm saves track`() {
        val fake = Fake()
        val vm = viewModel(fake, MutableStateFlow(data(music = track)))
        vm.onActiveTabChange(true)
        assertEquals(listOf(LyricLine(1f, "halo")), vm.uiState.value.lyrics)
        assertEquals(120f, vm.uiState.value.trackBpm, 0.001f)
        vm.onMusicPickerShown()
        vm.onMusicTrackSelected(track)
        assertFalse(vm.uiState.value.showMusicPicker)
        assertEquals(track, vm.uiState.value.trimmingTrack)
        vm.onTrimmerConfirmed(track)
        assertEquals(track, fake.music)
        assertNull(vm.uiState.value.trimmingTrack)
    }

    @Test
    fun `birth date selection saves and syncs`() {
        val fake = Fake()
        val vm = viewModel(fake)
        vm.onActiveTabChange(true)
        vm.onConfirmedAdultChange(true)
        vm.onDatePickerShown()
        assertTrue(vm.uiState.value.showDatePicker)
        vm.onBirthDateSelected(946684800000L)
        assertEquals("2000-01-01", vm.uiState.value.birthDate)
        assertEquals("2000-01-01", fake.syncedBirthDate)
        assertFalse(vm.uiState.value.showDatePicker)
        assertTrue(vm.isAdultVerified())
    }
}
