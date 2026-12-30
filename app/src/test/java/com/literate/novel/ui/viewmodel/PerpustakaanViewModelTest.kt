package com.literate.novel.ui.viewmodel

import com.literate.novel.data.BookshelfType
import com.literate.novel.data.ComicItem
import com.literate.novel.data.ComicType
import com.literate.novel.data.GuestStorage
import com.literate.novel.data.Novel
import com.literate.novel.data.ReadingProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
class PerpustakaanViewModelTest {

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
        shelf: BookshelfType? = null,
        progress: ReadingProgress? = null,
        adult: Boolean = false
    ) = Novel(
        id = id,
        title = "Novel $id",
        coverUrl = "",
        rating = 0.0,
        totalVotes = 0,
        status = "Ongoing",
        chapters = 10,
        genres = emptyList(),
        author = "",
        originalLanguage = "",
        releaseYear = 2026,
        synopsis = "",
        readingProgress = progress,
        bookshelf = shelf,
        isAdult = adult
    )

    private fun comic(id: String) = ComicItem(
        id = id,
        title = "Comic $id",
        type = ComicType.MANGA,
        path = "/$id",
        coverUrl = "",
        status = "Ongoing",
        genres = emptyList()
    )

    private fun progressEntry(id: String) = GuestStorage.ComicProgressEntry(
        comicId = id,
        title = "Comic $id",
        coverUrl = "",
        currentChapter = 3,
        totalChapters = 10,
        path = "/$id",
        updatedAt = 1L
    )

    private fun sampleData(
        savedOrderKeys: List<String> = listOf("n_b", "c_x")
    ) = buildPerpustakaanData(
        novels = listOf(
            novel("a", BookshelfType.CURRENTLY_READING),
            novel("b", BookshelfType.WANT_TO_READ),
            novel("c", BookshelfType.READ),
            novel("d", progress = ReadingProgress(2, 10, "hari ini")),
            novel("e")
        ),
        remoteNovels = listOf(
            novel("b", BookshelfType.WANT_TO_READ),
            novel("f", BookshelfType.READ)
        ),
        comicBookshelves = mapOf(
            "x" to BookshelfType.WANT_TO_READ,
            "y" to BookshelfType.CURRENTLY_READING
        ),
        bookmarkedComics = listOf(comic("x"), comic("y")),
        comicProgress = listOf(progressEntry("y"), progressEntry("z")),
        progressComics = listOf(comic("y"), comic("z")),
        savedOrderKeys = savedOrderKeys
    )

    private fun viewModel(
        load: () -> PerpustakaanData = { sampleData() },
        refreshes: MutableList<Unit> = mutableListOf(),
        removedNovels: MutableList<String> = mutableListOf(),
        removedComics: MutableList<String> = mutableListOf(),
        persistedOrders: MutableList<List<String>> = mutableListOf(),
        opened: MutableList<String> = mutableListOf(),
        changes: kotlinx.coroutines.flow.Flow<Unit> = emptyFlow()
    ) = PerpustakaanViewModel(
        loadLibrary = load,
        refreshCollections = { refreshes += Unit },
        removeNovelFromSaved = { removedNovels += it.id },
        removeComicFromSaved = { removedComics += it.id },
        persistSavedOrder = { persistedOrders += it },
        ensureComicRegistered = { opened += it.comicId },
        libraryChanges = changes
    )

    @Test
    fun `builder replicates pre-ViewModel derivations`() {
        val data = sampleData()
        // Reading: currently-reading shelf plus progress without shelf.
        assertEquals(listOf("a", "d"), data.readingNovels.map { it.id })
        // Collection: shelved/progress novels (a,b,c,d, remote f)
        // + comics (x,y,z).
        assertEquals(8, data.collectionCount)
        assertEquals(2, data.savedCount)
        // Finished reads the local catalog only, never remote "f" first.
        assertEquals("c", data.finishedNovel?.id)
        // Saved grid: comics precede novels in the map; persisted
        // order wins for ordering.
        assertEquals(listOf("c_x", "n_b"), data.savedItemMap.keys.toList())
        assertEquals(listOf("n_b", "c_x"), data.orderedKeys)
        assertEquals("Disimpan", data.savedItemMap.getValue("c_x").badgeText)
        assertEquals("Ch. 1", data.savedItemMap.getValue("n_b").badgeText)
    }

    @Test
    fun `locked age gate hides adult progress and saved comics`() {
        fun data(adultUnlocked: Boolean) = buildPerpustakaanData(
            novels = listOf(
                novel(
                    "syo_n9669bk", BookshelfType.WANT_TO_READ,
                    adult = true
                ),
                novel("adult_read", BookshelfType.READ, adult = true)
            ),
            remoteNovels = emptyList(),
            comicBookshelves = mapOf(
                "nh_1" to BookshelfType.WANT_TO_READ,
                "ms_2" to BookshelfType.WANT_TO_READ,
                "x" to BookshelfType.WANT_TO_READ
            ),
            bookmarkedComics = listOf(comic("nh_1"), comic("ms_2"), comic("x")),
            comicProgress = listOf(
                progressEntry("nh_1"), progressEntry("ms_2"), progressEntry("y")
            ),
            progressComics = listOf(comic("nh_1"), comic("ms_2"), comic("y")),
            savedOrderKeys = listOf("c_nh_1", "c_x"),
            adultUnlocked = adultUnlocked
        )
        val locked = data(adultUnlocked = false)
        assertEquals(listOf("y"), locked.comicProgress.map { it.comicId })
        assertEquals(listOf("c_x"), locked.savedItemMap.keys.toList())
        assertEquals(listOf("c_x"), locked.orderedKeys)
        assertEquals(2, locked.collectionCount) // x + y only
        assertEquals(1, locked.savedCount)

        val unlocked = data(adultUnlocked = true)
        assertEquals(
            listOf("nh_1", "ms_2", "y"),
            unlocked.comicProgress.map { it.comicId }
        )
        assertEquals(6, unlocked.collectionCount)
        assertEquals(4, unlocked.savedCount)
        assertNull(locked.finishedNovel)
        assertEquals("adult_read", unlocked.finishedNovel?.id)
    }

    @Test
    fun `builder orders unknown saved keys after persisted ones`() {
        val data = sampleData(savedOrderKeys = listOf("n_b", "stale"))
        assertEquals(listOf("n_b", "c_x"), data.orderedKeys)
        assertNull(sampleData().copy(finishedNovel = null).finishedNovel)
    }

    @Test
    fun `filter and manage mode events`() {
        val vm = viewModel()
        vm.onFilterSelected(1)
        assertEquals(1, vm.uiState.value.selectedFilterIndex)
        vm.onManageSavedToggle()
        assertTrue(vm.uiState.value.isManagingSaved)
        vm.onToggleSavedSelection("n_b")
        assertEquals(setOf("n_b"), vm.uiState.value.selectedSavedKeys)
        vm.onManageSavedToggle()
        assertFalse(vm.uiState.value.isManagingSaved)
        assertTrue(vm.uiState.value.selectedSavedKeys.isEmpty())
    }

    @Test
    fun `select all toggles between all and none`() {
        val vm = viewModel()
        vm.onToggleSelectAllSaved()
        assertEquals(
            setOf("n_b", "c_x"),
            vm.uiState.value.selectedSavedKeys
        )
        vm.onToggleSelectAllSaved()
        assertTrue(vm.uiState.value.selectedSavedKeys.isEmpty())
    }

    @Test
    fun `delete selected removes, persists order, exits manage when empty`() {
        val removedNovels = mutableListOf<String>()
        val removedComics = mutableListOf<String>()
        val persisted = mutableListOf<List<String>>()
        var loads = 0
        val vm = viewModel(
            load = {
                loads++
                if (loads == 1) sampleData()
                else sampleData(savedOrderKeys = emptyList())
                    .copy(savedItemMap = emptyMap(), orderedKeys = emptyList())
            },
            removedNovels = removedNovels,
            removedComics = removedComics,
            persistedOrders = persisted
        )
        vm.onManageSavedToggle()
        vm.onToggleSelectAllSaved()
        vm.onDeleteSelectedSaved()
        assertEquals(listOf("b"), removedNovels)
        assertEquals(listOf("x"), removedComics)
        assertEquals(listOf(emptyList<String>()), persisted)
        assertTrue(vm.uiState.value.selectedSavedKeys.isEmpty())
        assertFalse(vm.uiState.value.isManagingSaved)
        assertTrue(vm.uiState.value.data.orderedKeys.isEmpty())
    }

    @Test
    fun `persist saved order updates state ordering`() {
        val persisted = mutableListOf<List<String>>()
        val vm = viewModel(persistedOrders = persisted)
        vm.onPersistSavedOrder(listOf("c_x", "n_b"))
        assertEquals(listOf(listOf("c_x", "n_b")), persisted)
        assertEquals(
            listOf("c_x", "n_b"),
            vm.uiState.value.data.orderedKeys
        )
    }

    @Test
    fun `active tab refreshes collections, leaving exits manage mode`() {
        val refreshes = mutableListOf<Unit>()
        val vm = viewModel(refreshes = refreshes)
        vm.onActiveTabChange(true)
        assertEquals(1, refreshes.size)
        vm.onManageSavedToggle()
        vm.onToggleSavedSelection("n_b")
        vm.onDraggingSavedChange(true)
        vm.onActiveTabChange(false)
        assertFalse(vm.uiState.value.isManagingSaved)
        assertTrue(vm.uiState.value.selectedSavedKeys.isEmpty())
        assertFalse(vm.uiState.value.isDraggingSaved)
    }

    @Test
    fun `refresh reloads data but preserves filter and selection`() {
        var loads = 0
        val vm = viewModel(load = {
            loads++
            sampleData().copy(collectionCount = loads)
        })
        vm.onFilterSelected(1)
        vm.onToggleSavedSelection("n_b")
        vm.onRefresh()
        assertEquals(2, vm.uiState.value.data.collectionCount)
        assertEquals(1, vm.uiState.value.selectedFilterIndex)
        assertEquals(setOf("n_b"), vm.uiState.value.selectedSavedKeys)
    }

    @Test
    fun `collector is gated to the active tab`() {
        val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
        var loads = 0
        val vm = viewModel(
            load = {
                loads++
                sampleData().copy(collectionCount = loads)
            },
            changes = changes
        )
        // Constructor load only; no collection before activation.
        assertEquals(1, loads)
        changes.tryEmit(Unit)
        assertEquals(1, loads)

        // Activation starts collecting; the seam's initial
        // emission (snapshotFlow in production, explicit here) is
        // the activation reload.
        vm.onActiveTabChange(true)
        assertEquals(1, loads)
        changes.tryEmit(Unit) // initial emission
        assertEquals(2, loads)
        changes.tryEmit(Unit)
        assertEquals(3, loads)
        assertEquals(3, vm.uiState.value.data.collectionCount)

        // Leaving the tab cancels collection.
        vm.onActiveTabChange(false)
        changes.tryEmit(Unit)
        assertEquals(3, loads)

        // Reactivation collects again, initial emission reloads.
        vm.onActiveTabChange(true)
        changes.tryEmit(Unit) // initial emission
        assertEquals(4, loads)
        changes.tryEmit(Unit)
        assertEquals(5, loads)

        // Double activation must not stack collectors: one
        // emission still reloads exactly once.
        vm.onActiveTabChange(true)
        changes.tryEmit(Unit) // initial emission
        assertEquals(6, loads)
        changes.tryEmit(Unit)
        assertEquals(7, loads)
    }

    @Test
    fun `library changes reload, but never reorder mid-drag`() {
        val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
        var loads = 0
        val vm = viewModel(
            load = {
                loads++
                // Loads: 1 constructor, 2 activation, 3 first
                // change, 4 change mid-drag. The mid-drag load
                // returns a different order than the state holds,
                // so the assert below fails if the guard is absent.
                val order = when (loads) {
                    1, 2, 4 -> listOf("n_b", "c_x")
                    else -> listOf("c_x", "n_b")
                }
                sampleData(savedOrderKeys = order)
                    .copy(collectionCount = loads)
            },
            changes = changes
        )
        vm.onActiveTabChange(true)
        changes.tryEmit(Unit) // initial emission = activation reload
        changes.tryEmit(Unit)
        assertEquals(
            listOf("c_x", "n_b"),
            vm.uiState.value.data.orderedKeys
        )
        vm.onDraggingSavedChange(true)
        changes.tryEmit(Unit)
        // Data reloaded (count proves it) but the order the load
        // returned, n_b/c_x, must not replace the dragged order.
        assertEquals(4, vm.uiState.value.data.collectionCount)
        assertEquals(
            listOf("c_x", "n_b"),
            vm.uiState.value.data.orderedKeys
        )
    }

    @Test
    fun `reload prunes selections for removed items`() {
        var loads = 0
        val vm = viewModel(load = {
            loads++
            if (loads == 1) {
                sampleData()
            } else {
                // c_x removed elsewhere (e.g. cloud sync).
                sampleData(savedOrderKeys = listOf("n_b")).copy(
                    savedItemMap = sampleData().savedItemMap
                        .filterKeys { it == "n_b" },
                    orderedKeys = listOf("n_b")
                )
            }
        })
        vm.onManageSavedToggle()
        vm.onToggleSelectAllSaved()
        assertEquals(
            setOf("n_b", "c_x"),
            vm.uiState.value.selectedSavedKeys
        )
        // Even mid-drag, where the displayed order is kept, a
        // removed item leaves the selection.
        vm.onDraggingSavedChange(true)
        vm.onRefresh()
        assertEquals(
            listOf("n_b", "c_x"),
            vm.uiState.value.data.orderedKeys
        )
        assertEquals(
            setOf("n_b"),
            vm.uiState.value.selectedSavedKeys
        )
    }

    @Test
    fun `comic opened registers before navigation`() {
        val opened = mutableListOf<String>()
        val vm = viewModel(opened = opened)
        vm.onComicOpened(progressEntry("z"))
        assertEquals(listOf("z"), opened)
    }
}
