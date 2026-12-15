package com.literate.novel.ui.viewmodel

import androidx.lifecycle.ViewModel
import com.literate.novel.data.BookshelfType
import com.literate.novel.data.ComicItem
import com.literate.novel.data.ComicRepository
import com.literate.novel.data.Novel
import com.literate.novel.data.NovelRepository
import com.literate.novel.data.PrivacySettings
import com.literate.novel.data.UserProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Second screen in the singleton-to-ViewModel migration, following the
 * Notifikasi pilot (see docs/architecture.md, "UI state pattern").
 *
 * The ViewModel is the writer of this screen's state. It talks to the
 * legacy singletons only through the injected seams, so unit tests
 * substitute fakes and the singletons can be replaced behind the same
 * seams later. The singleton defaults are a strangler transition, not
 * the target shape. Writing the export file stays in the composable:
 * it needs a Context, which is a platform effect, not state.
 */
data class PrivasiExportData(
    val name: String = "",
    val username: String = "",
    val email: String = "",
    val bio: String = "",
    val novelCount: Int = 0,
    val novelTitles: List<String> = emptyList(),
    // Dialog count sums every shelf, export titles are de-duplicated;
    // that pre-ViewModel distinction is preserved.
    val comicCount: Int = 0,
    val comicTitles: List<String> = emptyList()
)

/**
 * Pure builder for the download-dialog snapshot. The comic count sums
 * every shelf while export titles are de-duplicated by id; that
 * pre-ViewModel distinction is intentional and locked by unit tests.
 */
internal fun buildPrivasiExportData(
    profile: UserProfile,
    novels: List<Novel>,
    comicShelves: List<List<ComicItem>>
): PrivasiExportData {
    val shelvedNovels = novels.filter { it.bookshelf != null }
    return PrivasiExportData(
        name = profile.name,
        username = profile.username,
        email = profile.email,
        bio = profile.bio,
        novelCount = shelvedNovels.size,
        novelTitles = shelvedNovels.map { it.title },
        comicCount = comicShelves.sumOf { it.size },
        comicTitles = comicShelves.flatten()
            .distinctBy { it.id }.map { it.title }
    )
}

data class PrivasiUiState(
    val settings: PrivacySettings = PrivacySettings(),
    val isSaved: Boolean = false,
    val activeInfoDialog: String? = null,
    val exportData: PrivasiExportData = PrivasiExportData()
)

class PrivasiViewModel(
    private val loadSettings: () -> PrivacySettings =
        { NovelRepository.privacySettings },
    private val saveSettings: (PrivacySettings) -> Unit =
        { NovelRepository.updatePrivacySettings(it) },
    private val loadExportData: () -> PrivasiExportData = {
        buildPrivasiExportData(
            profile = NovelRepository.userProfile,
            novels = NovelRepository.novels,
            comicShelves = BookshelfType.entries
                .map { ComicRepository.getBookmarkedComics(it) }
        )
    }
) : ViewModel() {

    // Export data (email, bio, collection titles) is loaded lazily
    // only when the download dialog opens, never on entry.
    private val _uiState = MutableStateFlow(
        PrivasiUiState(settings = loadSettings())
    )
    val uiState: StateFlow<PrivasiUiState> = _uiState.asStateFlow()

    /**
     * The ViewModel is Activity-scoped (no NavHost yet), so it outlives
     * one visit while settings and profile can still change elsewhere
     * (cloud sync, account reset). The screen calls this on entry so it
     * never renders, or overwrites newer data with, a stale copy;
     * transient flags reset like they did pre-ViewModel.
     */
    fun onRefresh() {
        // Fresh state also clears any export snapshot from the
        // previous visit, so email/bio do not linger in UiState.
        _uiState.value = PrivasiUiState(settings = loadSettings())
    }

    fun onVisibilityChange(visibility: String) =
        update { it.copy(profileVisibility = visibility) }

    fun onShowLibraryChange(enabled: Boolean) =
        update { it.copy(showLibrary = enabled) }

    fun onShowProgressChange(enabled: Boolean) =
        update { it.copy(showReadingProgress = enabled) }

    fun onInfoDialogShown(kind: String) {
        // The download summary must reflect the collection as it is
        // when the dialog opens, as it did pre-ViewModel.
        val exportData = if (kind == "download") loadExportData()
            else _uiState.value.exportData
        _uiState.update { it.copy(activeInfoDialog = kind, exportData = exportData) }
    }

    fun onInfoDialogDismissed() =
        _uiState.update { it.copy(activeInfoDialog = null) }

    /** Explicit save button: same persistence as a toggle, plus the saved flag. */
    fun onSaveClick() {
        update { it }
        _uiState.update { it.copy(isSaved = true) }
    }

    // Every toggle persists immediately, matching the pre-ViewModel
    // behaviour; fields without a toggle (showRatingAndReview) survive
    // via copy. The transform runs inside StateFlow.update so
    // concurrent events cannot overwrite each other from the same stale
    // copy; persist runs outside the update block so its side effect
    // is not repeated on CAS retry.
    private fun update(transform: (PrivacySettings) -> PrivacySettings) {
        var updated: PrivacySettings? = null
        _uiState.update { state ->
            val next = transform(state.settings)
            updated = next
            state.copy(settings = next, isSaved = false)
        }
        saveSettings(checkNotNull(updated))
    }
}
