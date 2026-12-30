package com.literate.novel.ui.viewmodel

import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.literate.novel.data.AgeGate
import com.literate.novel.data.BookshelfType
import com.literate.novel.data.ComicItem
import com.literate.novel.data.ComicRepository
import com.literate.novel.data.GuestStorage
import com.literate.novel.data.Novel
import com.literate.novel.data.NovelRepository
import com.literate.novel.data.SupabaseSync
import com.literate.novel.ui.components.CollectionGridItem
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Third screen in the singleton-to-ViewModel migration, following the
 * Notifikasi pilot and Privasi (see docs/architecture.md, "UI state
 * pattern").
 *
 * The ViewModel is the writer of this screen's state and talks to the
 * legacy singletons only through the injected seams; the singleton
 * defaults are a strangler transition, not the target shape. Unlike
 * the overlay screens, this tab lives in a pager and its data can
 * change while it is visible (cloud collection sync, bookshelf edits
 * elsewhere), so the default [libraryChanges] seam bridges the
 * singletons' Compose snapshot state into a Flow and the ViewModel
 * reloads on every change, matching the recomposition the screen
 * relied on pre-ViewModel. Collection is gated to the active tab:
 * this ViewModel is Activity-scoped, and collecting while another
 * tab is visible would pay a full reload on the main thread for
 * background catalogue enrichment the user cannot see. Activation
 * starts collecting and the seam's initial emission is the entry
 * reload, so [libraryChanges] must emit an initial value on
 * collect (snapshotFlow does); leaving the tab cancels.
 */
data class PerpustakaanData(
    val readingNovels: List<Novel> = emptyList(),
    val comicProgress: List<GuestStorage.ComicProgressEntry> = emptyList(),
    val savedItemMap: Map<String, CollectionGridItem> = emptyMap(),
    val savedOrderKeys: List<String> = emptyList(),
    val orderedKeys: List<String> = emptyList(),
    val collectionCount: Int = 0,
    val savedCount: Int = 0,
    val finishedNovel: Novel? = null
)

/** Saved keys first in their persisted order, then the rest. */
internal fun orderedSavedKeys(
    itemKeys: Collection<String>,
    savedOrderKeys: List<String>
): List<String> {
    val validOrder = savedOrderKeys.filter { it in itemKeys }
    val remainingOrder = itemKeys.filter { it !in validOrder }
    return validOrder + remainingOrder
}

/**
 * Pure derivation of everything the screen renders, replicating the
 * pre-ViewModel remember blocks exactly: novels de-duplicated by id
 * across local and remote catalogs, comics from every shelf plus
 * reading progress, the finished section reads the local catalog
 * only, and saved comics precede saved novels in the grid map.
 *
 * Adult (nh_/ms_) entries are dropped here, fail-closed, unless
 * [adultUnlocked]: reading progress is persisted raw, so a locked
 * gate must not surface its cover/title in Lanjutkan Membaca (or
 * the saved grid / collection count) just because it was read
 * while unlocked. Filtering in the builder, not only at the call
 * site, keeps every caller honest.
 */
internal fun buildPerpustakaanData(
    novels: List<Novel>,
    remoteNovels: List<Novel>,
    comicBookshelves: Map<String, BookshelfType>,
    bookmarkedComics: List<ComicItem>,
    comicProgress: List<GuestStorage.ComicProgressEntry>,
    progressComics: List<ComicItem>,
    savedOrderKeys: List<String>,
    adultUnlocked: Boolean = false
): PerpustakaanData {
    val visibleProgress = if (adultUnlocked) comicProgress
        else comicProgress.filterNot { AgeGate.isAdultItem(it.comicId) }
    val visibleBookmarked = if (adultUnlocked) bookmarkedComics
        else bookmarkedComics.filterNot { AgeGate.isAdultItem(it.id) }
    val visibleProgressComics = if (adultUnlocked) progressComics
        else progressComics.filterNot { AgeGate.isAdultItem(it.id) }
    val allNovels = (novels + remoteNovels).distinctBy { it.id }
        .filter {
            adultUnlocked ||
                (!it.isAdult && !AgeGate.isAdultItem(it.id))
        }
    val bookmarkedNovels = allNovels
        .filter { it.bookshelf != null || it.readingProgress != null }
    val allComics = (visibleBookmarked + visibleProgressComics)
        .distinctBy { it.id }
    val savedNovels = bookmarkedNovels
        .filter { it.bookshelf == BookshelfType.WANT_TO_READ }
    val savedComics = allComics
        .filter { comicBookshelves[it.id] == BookshelfType.WANT_TO_READ }

    val itemMap = LinkedHashMap<String, CollectionGridItem>().apply {
        savedComics.forEach { comic ->
            put(
                "c_${comic.id}",
                CollectionGridItem(
                    key = "c_${comic.id}",
                    title = comic.title,
                    coverUrl = comic.coverUrl,
                    fallbackTitle = comic.title,
                    badgeText = comicBookshelves[comic.id]?.label ?: "Disimpan",
                    payload = comic
                )
            )
        }
        savedNovels.forEach { novel ->
            put(
                "n_${novel.id}",
                CollectionGridItem(
                    key = "n_${novel.id}",
                    title = novel.title,
                    coverUrl = novel.coverUrl,
                    fallbackTitle = novel.originalTitle.ifBlank { novel.title },
                    badgeText = novel.readingProgress
                        ?.let { "Ch. ${it.currentChapter}" } ?: "Ch. 1",
                    payload = novel
                )
            )
        }
    }

    return PerpustakaanData(
        readingNovels = allNovels.filter {
            it.bookshelf == BookshelfType.CURRENTLY_READING ||
                (it.bookshelf == null && it.readingProgress != null)
        },
        comicProgress = visibleProgress,
        savedItemMap = itemMap,
        savedOrderKeys = savedOrderKeys,
        orderedKeys = orderedSavedKeys(itemMap.keys, savedOrderKeys),
        collectionCount = bookmarkedNovels.size + allComics.size,
        savedCount = savedNovels.size + savedComics.size,
        // Local catalog only, same adult predicate as allNovels:
        // a READ adult title must not surface while locked.
        finishedNovel = novels.filter {
            adultUnlocked ||
                (!it.isAdult && !AgeGate.isAdultItem(it.id))
        }.firstOrNull { it.bookshelf == BookshelfType.READ }
    )
}

data class PerpustakaanUiState(
    val data: PerpustakaanData = PerpustakaanData(),
    val selectedFilterIndex: Int = 0,
    val isManagingSaved: Boolean = false,
    val selectedSavedKeys: Set<String> = emptySet(),
    val isDraggingSaved: Boolean = false,
    val capDropNotice: String? = null
)

class PerpustakaanViewModel(
    private val loadLibrary: () -> PerpustakaanData = {
        val adultUnlocked = AgeGate.isAdult()
        // Filter before ensureComicRegistered: registering a locked
        // adult entry would seed the lookup with its title/cover.
        val progress = GuestStorage.loadAllComicProgress()
            .filter { adultUnlocked || !AgeGate.isAdultItem(it.comicId) }
        buildPerpustakaanData(
            novels = NovelRepository.novels +
                NovelRepository.offlineDownloadNovels(),
            remoteNovels = NovelRepository.remoteNovels,
            comicBookshelves = ComicRepository.comicBookshelves,
            bookmarkedComics = BookshelfType.entries
                .flatMap { ComicRepository.getBookmarkedComics(it) },
            comicProgress = progress,
            progressComics = progress.mapNotNull { entry ->
                ComicRepository.ensureComicRegistered(entry)
                ComicRepository.getComicById(entry.comicId)
            },
            savedOrderKeys = GuestStorage.loadSavedOrder(),
            adultUnlocked = adultUnlocked
        )
    },
    private val refreshCollections: () -> Unit =
        { SupabaseSync.refreshCollectionsNow() },
    private val loadCapDropNotice: () -> String? =
        { GuestStorage.capDropNotice },
    private val dismissCapDropNotice: () -> Unit =
        { GuestStorage.dismissCapDropNotice() },
    private val removeNovelFromSaved: (Novel) -> Unit =
        { NovelRepository.updateBookshelf(it.id, null, it.chaptersList) },
    private val removeComicFromSaved: (ComicItem) -> Unit =
        { ComicRepository.updateComicBookshelf(it, null) },
    private val persistSavedOrder: (List<String>) -> Unit = { keys ->
        GuestStorage.saveSavedOrder(keys)
        SupabaseSync.pushCollectionOrder(keys)
    },
    private val ensureComicRegistered:
        (GuestStorage.ComicProgressEntry) -> Unit =
        { ComicRepository.ensureComicRegistered(it) },
    private val libraryChanges: Flow<Unit> = snapshotFlow {
        listOf(
            NovelRepository.novels,
            NovelRepository.remoteNovels,
            NovelRepository.legacyOfflineVersion,
            com.literate.novel.data.DownloadManager
                .downloadedNovelChapters.toMap(),
            ComicRepository.comicBookshelves,
            GuestStorage.capDropNotice,
            SupabaseSync.collectionOrderVersion,
            // Logout/login/unlock must reload even when no
            // collection changed (adult covers after lock).
            AgeGate.gateVersion
        )
    }.map { }
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        PerpustakaanUiState(
            data = loadLibrary(),
            capDropNotice = loadCapDropNotice()
        )
    )
    val uiState: StateFlow<PerpustakaanUiState> = _uiState.asStateFlow()

    private var changesJob: Job? = null

    /**
     * Explicit reload. Entry refresh for this tab is
     * [onActiveTabChange] with `true`, which also starts the change
     * collector; the screen does not call both. Filter, manage
     * mode, and selection are not reset: this tab lives in a pager,
     * so pre-ViewModel remember state survived tab switches too.
     */
    fun onRefresh() = reloadLibrary()

    fun onActiveTabChange(isActive: Boolean) {
        if (isActive) {
            refreshCollections()
            // No explicit reload and no drop(1): the seam must emit
            // an initial value on collect (snapshotFlow does), and
            // that emission is the activation reload. Whenever
            // subscription actually starts it reads current data,
            // so no change can fall between reload and subscribe.
            changesJob?.cancel()
            changesJob = viewModelScope.launch {
                libraryChanges.collect { reloadLibrary() }
            }
        } else {
            changesJob?.cancel()
            changesJob = null
            // Leaving the tab exits manage mode, as before.
            _uiState.update { state ->
                if (state.isManagingSaved) {
                    state.copy(
                        isManagingSaved = false,
                        selectedSavedKeys = emptySet(),
                        isDraggingSaved = false
                    )
                } else {
                    state
                }
            }
        }
    }

    fun onDismissCapDropNotice() {
        dismissCapDropNotice()
        _uiState.update { it.copy(capDropNotice = null) }
    }

    fun onFilterSelected(index: Int) =
        _uiState.update { it.copy(selectedFilterIndex = index) }

    fun onManageSavedToggle() {
        _uiState.update { state ->
            val managing = !state.isManagingSaved
            state.copy(
                isManagingSaved = managing,
                selectedSavedKeys =
                    if (managing) state.selectedSavedKeys else emptySet(),
                isDraggingSaved =
                    if (managing) state.isDraggingSaved else false
            )
        }
    }

    fun onToggleSavedSelection(key: String) {
        _uiState.update { state ->
            state.copy(
                selectedSavedKeys = if (key in state.selectedSavedKeys) {
                    state.selectedSavedKeys - key
                } else {
                    state.selectedSavedKeys + key
                }
            )
        }
    }

    fun onToggleSelectAllSaved() {
        _uiState.update { state ->
            val orderedKeys = state.data.orderedKeys
            val allSelected = orderedKeys.isNotEmpty() &&
                orderedKeys.all { it in state.selectedSavedKeys }
            state.copy(
                selectedSavedKeys =
                    if (allSelected) emptySet() else orderedKeys.toSet()
            )
        }
    }

    fun onDeleteSelectedSaved() {
        val state = _uiState.value
        state.selectedSavedKeys.forEach { key ->
            when (val payload = state.data.savedItemMap[key]?.payload) {
                is ComicItem -> removeComicFromSaved(payload)
                is Novel -> removeNovelFromSaved(payload)
            }
        }
        val updatedOrder = state.data.savedOrderKeys
            .filter { it !in state.selectedSavedKeys }
        persistSavedOrder(updatedOrder)
        reloadLibrary()
        _uiState.update { current ->
            current.copy(
                data = current.data.copy(
                    savedOrderKeys = updatedOrder,
                    orderedKeys = orderedSavedKeys(
                        current.data.savedItemMap.keys,
                        updatedOrder
                    )
                ),
                selectedSavedKeys = emptySet(),
                // Manage mode ends when the saved order runs out,
                // matching the pre-ViewModel check.
                isManagingSaved = current.isManagingSaved &&
                    updatedOrder.isNotEmpty()
            )
        }
    }

    fun onDraggingSavedChange(isDragging: Boolean) =
        _uiState.update { it.copy(isDraggingSaved = isDragging) }

    /** Drag reorder finished in the grid; persist the final order. */
    fun onPersistSavedOrder(keys: List<String>) {
        persistSavedOrder(keys)
        _uiState.update { state ->
            state.copy(
                data = state.data.copy(
                    savedOrderKeys = keys,
                    orderedKeys = orderedSavedKeys(
                        state.data.savedItemMap.keys,
                        keys
                    )
                )
            )
        }
    }

    /** Register a progress comic before navigation, as before. */
    fun onComicOpened(entry: GuestStorage.ComicProgressEntry) =
        ensureComicRegistered(entry)

    private fun reloadLibrary() {
        val loaded = loadLibrary()
        _uiState.update { state ->
            // A reload mid-drag must not yank the order from under
            // the user's finger; the pre-ViewModel screen likewise
            // skipped order reloads while dragging.
            val data = if (state.isDraggingSaved) {
                loaded.copy(
                    savedOrderKeys = state.data.savedOrderKeys,
                    orderedKeys = state.data.orderedKeys
                )
            } else {
                loaded
            }
            state.copy(
                data = data,
                capDropNotice = loadCapDropNotice(),
                // Prune ghost selections: an item removed by cloud
                // sync must not stay selected or counted.
                // Intersect with the loaded keys, not data's: mid-drag
                // data keeps the old order, but a removed item must
                // still leave the selection.
                selectedSavedKeys = state.selectedSavedKeys
                    .intersect(loaded.orderedKeys.toSet())
            )
        }
    }
}
