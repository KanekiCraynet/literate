package com.literate.novel.ui.viewmodel

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.literate.novel.data.AgeGate
import com.literate.novel.data.BookshelfType
import com.literate.novel.data.ComicItem
import com.literate.novel.data.ComicRepository
import com.literate.novel.data.GuestStorage
import com.literate.novel.data.LyricLine
import com.literate.novel.data.LyricsApi
import com.literate.novel.data.MusicCatalogApi
import com.literate.novel.data.Novel
import com.literate.novel.data.NovelRepository
import com.literate.novel.data.ProfileMusicPlayer
import com.literate.novel.data.ProfileMusicTrack
import com.literate.novel.data.SupabaseSync
import com.literate.novel.data.UserProfile
import com.literate.novel.ui.components.CollectionGridItem
import com.literate.novel.ui.theme.MintPrimary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.literate.novel.core.AppLog

/**
 * Profile tab in the singleton-to-ViewModel migration (see
 * docs/architecture.md, "UI state pattern"). Pager-tab variant
 * like Perpustakaan: profile, collection and sync state change
 * while the tab is visible, so the default [profileChanges] seam
 * bridges the singletons' snapshot state into a Flow and the
 * initial emission is the entry reload. Collection is gated to
 * the active tab by the composable ([onActiveTabChange] /
 * [onLeave]) so a background tab never reloads on the main
 * thread for changes made elsewhere.
 *
 * Platform effects stay in the composable: avatar/banner bitmap
 * decoding, the crash-report and download-folder sections (file
 * and SAF access), and the music player's live playback state,
 * which is snapshot state the UI reads directly. Everything the
 * screen itself owned — collection management, music picker and
 * lyrics, age verification — is state here.
 */
data class ProfilData(
    val isLoggedIn: Boolean = false,
    val profile: UserProfile = UserProfile("", "", "", "", 0, 0, 0, emptyList()),
    val avatarImagePath: String = "",
    val bannerImagePath: String = "",
    val avatarColor: Long = 0xFF1F1E2E,
    val bannerColor: Long = 0xFF2B2D31L,
    val avatarText: String = "G",
    val profileMusic: ProfileMusicTrack? = null,
    val savedMusicTracks: List<ProfileMusicTrack> = emptyList(),
    val syncError: String? = null,
    val isSyncingAuthProfile: Boolean = false,
    val collectionOrderVersion: Long = 0L,
    val collectionNovels: List<Novel> = emptyList(),
    val collectionComics: List<ComicItem> = emptyList(),
    val comicProgressIds: Set<String> = emptySet(),
    val comicShelves: Map<String, BookshelfType?> = emptyMap(),
    val accurateGenres: List<String> = emptyList()
) {
    /** Grid items keyed c_<id>/n_<id>, comics first as pre-ViewModel. */
    val collectionItemMap: Map<String, CollectionGridItem>
        get() = LinkedHashMap<String, CollectionGridItem>().apply {
            collectionComics.forEach { comic ->
                val shelfLabel = comicShelves[comic.id]?.label
                    ?: if (comic.id in comicProgressIds) {
                        "Sedang Dibaca"
                    } else "Disimpan"
                put(
                    "c_${comic.id}",
                    CollectionGridItem(
                        key = "c_${comic.id}",
                        title = comic.title,
                        coverUrl = comic.coverUrl,
                        fallbackTitle = comic.title,
                        badgeText = shelfLabel,
                        badgeColor = MintPrimary,
                        payload = comic
                    )
                )
            }
            collectionNovels.forEach { novel ->
                put(
                    "n_${novel.id}",
                    CollectionGridItem(
                        key = "n_${novel.id}",
                        title = novel.title,
                        coverUrl = novel.coverUrl,
                        fallbackTitle = novel.originalTitle.ifBlank { novel.title },
                        badgeText = novel.readingProgress?.let {
                            "Ch. ${it.currentChapter}"
                        } ?: novel.bookshelf?.label ?: "${novel.chapters} Ch",
                        badgeColor = MintPrimary,
                        payload = novel
                    )
                )
            }
        }
}

data class ProfilUiState(
    val data: ProfilData = ProfilData(),
    val showMusicPicker: Boolean = false,
    val trimmingTrack: ProfileMusicTrack? = null,
    val isManagingCollection: Boolean = false,
    val selectedCollectionKeys: Set<String> = emptySet(),
    val isDraggingCollection: Boolean = false,
    val lyrics: List<LyricLine> = emptyList(),
    val trackBpm: Float = 95f,
    val birthDate: String? = null,
    val showDatePicker: Boolean = false,
    val confirmedAdult: Boolean = false
) {
    fun orderedCollectionKeys(orderKeys: List<String>): List<String> {
        val itemMap = data.collectionItemMap
        val valid = orderKeys.filter { it in itemMap }
        val remaining = itemMap.keys.filter { it !in valid }
        return valid + remaining
    }
}

class ProfilViewModel(
    private val profileChanges: Flow<ProfilData> = snapshotFlow {
        val collectionNovels = (NovelRepository.novels + NovelRepository.remoteNovels)
            .distinctBy { it.id }
            .filter { it.bookshelf != null || it.readingProgress != null }
        val comicProgressEntries = GuestStorage.loadAllComicProgress()
        val bookmarked = BookshelfType.entries
            .flatMap { ComicRepository.getBookmarkedComics(it) }
        val fromProgress = comicProgressEntries.mapNotNull { entry ->
            ComicRepository.ensureComicRegistered(entry)
            ComicRepository.getComicById(entry.comicId)
        }
        val collectionComics = (bookmarked + fromProgress).distinctBy { it.id }
        ProfilData(
            isLoggedIn = NovelRepository.isLoggedIn,
            profile = NovelRepository.userProfile,
            avatarImagePath = NovelRepository.avatarImagePath,
            bannerImagePath = NovelRepository.bannerImagePath,
            avatarColor = NovelRepository.avatarColor,
            bannerColor = NovelRepository.bannerColor,
            avatarText = NovelRepository.avatarText,
            profileMusic = NovelRepository.profileMusic,
            savedMusicTracks = NovelRepository.savedMusicTracks,
            syncError = SupabaseSync.lastSyncError,
            isSyncingAuthProfile = SupabaseSync.isSyncingAuthProfile,
            collectionOrderVersion = SupabaseSync.collectionOrderVersion,
            collectionNovels = collectionNovels,
            collectionComics = collectionComics,
            comicProgressIds = comicProgressEntries.map { it.comicId }.toSet(),
            comicShelves = collectionComics.associate {
                it.id to ComicRepository.getComicBookshelf(it.id)
            },
            accurateGenres = NovelRepository.computeAccurateFavoriteGenres()
                .ifEmpty { NovelRepository.userProfile.favoriteGenres }
        )
    },
    private val loadCollectionOrder: () -> List<String> =
        { GuestStorage.loadCollectionOrder() },
    private val saveCollectionOrder: (List<String>) -> Unit = { order ->
        GuestStorage.saveCollectionOrder(order)
        SupabaseSync.pushCollectionOrder(order)
    },
    private val removeComicFromShelf: (ComicItem) -> Unit =
        { ComicRepository.updateComicBookshelf(it, null) },
    private val removeNovelFromShelf: (Novel) -> Unit =
        { NovelRepository.updateBookshelf(it.id, null, it.chaptersList) },
    private val refreshCollections: () -> Unit =
        { SupabaseSync.refreshCollectionsNow() },
    private val prefetchMusicCatalog: suspend () -> Unit =
        { MusicCatalogApi.getForYouSongs() },
    private val stopMusic: () -> Unit = { ProfileMusicPlayer.stop() },
    private val toggleMusic: (ProfileMusicTrack, (String) -> Unit) -> Unit =
        { track, onError ->
            ProfileMusicPlayer.togglePlay30s(
                track = track,
                startSeconds = track.startSeconds,
                onError = onError
            )
        },
    private val setProfileMusic: (ProfileMusicTrack?) -> Unit =
        { NovelRepository.setProfileMusicTrack(it) },
    private val loadLyrics: suspend (ProfileMusicTrack) -> Pair<List<LyricLine>, Float> =
        { track ->
            val lyrics = LyricsApi.getLyrics(
                title = track.title,
                artist = track.artist,
                durationSeconds = track.durationSeconds
            )
            lyrics to LyricsApi.getTrackBpm(
                title = track.title,
                artist = track.artist,
                lyrics = lyrics
            )
        },
    private val retrySync: () -> Unit = { SupabaseSync.retrySync() },
    private val clearSyncError: () -> Unit = { SupabaseSync.clearSyncError() },
    private val loadBirthDate: () -> String? = { AgeGate.birthDate() },
    private val isAdult: () -> Boolean = { AgeGate.isAdult() },
    private val setBirthDate: (Long) -> Boolean = { AgeGate.setBirthDate(it) },
    private val syncBirthDate: (String) -> Unit = { SupabaseSync.syncBirthDate(it) }
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        ProfilUiState(birthDate = loadBirthDate())
    )
    val uiState: StateFlow<ProfilUiState> = _uiState.asStateFlow()

    /**
     * Drag order for the collection grid. The grid mutates this
     * list in place while dragging (its contract), so it lives
     * outside UiState; the ViewModel reloads it on entry and on
     * cloud order changes, never under an in-flight drag.
     */
    val collectionOrderKeys: SnapshotStateList<String> = mutableStateListOf()

    private var collectJob: Job? = null
    private var lyricsJob: Job? = null
    private var lastOrderVersion: Long? = null
    private var lastLyricsTrackKey: String? = null
    private var refreshedThisVisit = false
    private var prefetched = false

    fun onActiveTabChange(isActiveTab: Boolean) {
        if (!isActiveTab) {
            if (_uiState.value.isManagingCollection) {
                _uiState.update {
                    it.copy(
                        isManagingCollection = false,
                        selectedCollectionKeys = emptySet(),
                        isDraggingCollection = false
                    )
                }
            }
            collectJob?.cancel()
            collectJob = null
            refreshedThisVisit = false
            return
        }
        if (collectJob?.isActive == true) return
        collectJob = viewModelScope.launch {
            profileChanges.collect { data ->
                _uiState.update { it.copy(data = data) }
                // Guest prompt returns before any refresh
                // pre-ViewModel; only a signed-in visit refreshes
                // collections and warms the music catalog, once.
                if (data.isLoggedIn && !refreshedThisVisit) {
                    refreshedThisVisit = true
                    refreshCollections()
                    if (!prefetched) {
                        prefetched = true
                        viewModelScope.launch {
                            try {
                                prefetchMusicCatalog()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                AppLog.swallowed("ProfilViewModel", e)
                            }
                        }
                    }
                }
                if (lastOrderVersion != data.collectionOrderVersion &&
                    !_uiState.value.isDraggingCollection
                ) {
                    lastOrderVersion = data.collectionOrderVersion
                    reloadCollectionOrder()
                }
                val track = data.profileMusic
                val trackKey = track?.let {
                    "${it.videoId}|${it.title}|${it.artist}"
                }
                if (trackKey != lastLyricsTrackKey) {
                    lastLyricsTrackKey = trackKey
                    loadLyricsFor(track)
                }
            }
        }
    }

    /** Screen disposed: stop playback and collection, as pre-ViewModel. */
    fun onLeave() {
        stopMusic()
        collectJob?.cancel()
        collectJob = null
        lyricsJob?.cancel()
        // Re-entry must reload order and lyrics like the old
        // remember reset, not reuse this visit's copies.
        lastOrderVersion = null
        lastLyricsTrackKey = null
        refreshedThisVisit = false
        prefetched = false
        _uiState.update {
            it.copy(
                showMusicPicker = false,
                trimmingTrack = null,
                isManagingCollection = false,
                selectedCollectionKeys = emptySet(),
                isDraggingCollection = false,
                lyrics = emptyList(),
                trackBpm = 95f,
                birthDate = loadBirthDate(),
                showDatePicker = false,
                confirmedAdult = false
            )
        }
    }

    private fun reloadCollectionOrder() {
        collectionOrderKeys.clear()
        collectionOrderKeys.addAll(loadCollectionOrder())
    }

    private fun loadLyricsFor(track: ProfileMusicTrack?) {
        lyricsJob?.cancel()
        _uiState.update { it.copy(lyrics = emptyList(), trackBpm = 95f) }
        if (track == null) return
        lyricsJob = viewModelScope.launch {
            try {
                val (lyrics, bpm) = loadLyrics(track)
                _uiState.update { it.copy(lyrics = lyrics, trackBpm = bpm) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.swallowed("ProfilViewModel", e)
            }
        }
    }

    fun isAdultVerified(): Boolean = isAdult()

    // --- music -------------------------------------------------
    fun onMusicPickerShown() =
        _uiState.update { it.copy(showMusicPicker = true) }

    fun onMusicPickerDismissed() =
        _uiState.update { it.copy(showMusicPicker = false) }

    fun onMusicTrackSelected(track: ProfileMusicTrack) =
        _uiState.update {
            it.copy(showMusicPicker = false, trimmingTrack = track)
        }

    fun onTrimmerDismissed() =
        _uiState.update { it.copy(trimmingTrack = null) }

    fun onTrimmerConfirmed(track: ProfileMusicTrack) {
        setProfileMusic(track)
        _uiState.update { it.copy(trimmingTrack = null) }
    }

    fun onToggleMusic(track: ProfileMusicTrack, onError: (String) -> Unit) =
        toggleMusic(track, onError)

    // --- sync error --------------------------------------------
    fun onRetrySync() = retrySync()
    fun onDismissSyncError() = clearSyncError()

    // --- age verification --------------------------------------
    fun onConfirmedAdultChange(confirmed: Boolean) =
        _uiState.update { it.copy(confirmedAdult = confirmed) }

    fun onDatePickerShown() =
        _uiState.update { it.copy(showDatePicker = true) }

    fun onDatePickerDismissed() =
        _uiState.update { it.copy(showDatePicker = false) }

    fun onBirthDateSelected(millis: Long?) {
        if (millis != null && setBirthDate(millis)) {
            val saved = loadBirthDate()
            _uiState.update { it.copy(birthDate = saved) }
            saved?.let { syncBirthDate(it) }
        }
        _uiState.update { it.copy(showDatePicker = false) }
    }

    // --- collection management ---------------------------------
    fun onToggleManaging() {
        _uiState.update { state ->
            val managing = !state.isManagingCollection
            state.copy(
                isManagingCollection = managing,
                selectedCollectionKeys = if (managing) {
                    state.selectedCollectionKeys
                } else emptySet(),
                isDraggingCollection = if (managing) {
                    state.isDraggingCollection
                } else false
            )
        }
    }

    fun onToggleSelectAll(orderedKeys: List<String>) {
        _uiState.update { state ->
            val allSelected = orderedKeys.isNotEmpty() &&
                orderedKeys.all { it in state.selectedCollectionKeys }
            state.copy(
                selectedCollectionKeys = if (allSelected) {
                    emptySet()
                } else orderedKeys.toSet()
            )
        }
    }

    fun onToggleSelect(key: String) {
        _uiState.update { state ->
            state.copy(
                selectedCollectionKeys = if (key in state.selectedCollectionKeys) {
                    state.selectedCollectionKeys - key
                } else state.selectedCollectionKeys + key
            )
        }
    }

    fun onDraggingChange(dragging: Boolean) =
        _uiState.update { it.copy(isDraggingCollection = dragging) }

    fun onPersistOrder(order: List<String>) = saveCollectionOrder(order)

    fun onDeleteSelected() {
        val state = _uiState.value
        val itemMap = state.data.collectionItemMap
        state.selectedCollectionKeys.forEach { key ->
            when (val payload = itemMap[key]?.payload) {
                is ComicItem -> removeComicFromShelf(payload)
                is Novel -> removeNovelFromShelf(payload)
            }
        }
        collectionOrderKeys.removeAll(state.selectedCollectionKeys)
        saveCollectionOrder(collectionOrderKeys.toList())
        _uiState.update {
            it.copy(
                selectedCollectionKeys = emptySet(),
                isManagingCollection = collectionOrderKeys.isNotEmpty()
            )
        }
    }
}
