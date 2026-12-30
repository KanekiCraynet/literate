package com.literate.novel.ui.viewmodel

import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.literate.novel.data.BookshelfType
import com.literate.novel.data.Novel
import com.literate.novel.data.NovelRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Home screen in the singleton-to-ViewModel migration (see
 * docs/architecture.md, "UI state pattern"). The screen is
 * read-only: the ViewModel derives its sections from the catalog
 * snapshot seam, bridging the repository's Compose snapshot state
 * into a Flow so updates recompose exactly as they did when the
 * screen read the singleton directly.
 */
data class BerandaUiState(
    val featuredNovels: List<Novel> = emptyList(),
    val readingNovels: List<Novel> = emptyList(),
    val spotlightNovel: Novel? = null,
    val catalogNovels: List<Novel> = emptyList()
)

/** Pure section derivation, identical to the pre-ViewModel remembers. */
internal fun buildBerandaState(
    allNovels: List<Novel>,
    remoteNovels: List<Novel>
): BerandaUiState = BerandaUiState(
    featuredNovels = allNovels.take(12),
    readingNovels = allNovels.filter {
        it.bookshelf == BookshelfType.CURRENTLY_READING
    },
    spotlightNovel = allNovels.firstOrNull { it.id == "lotm" }
        ?: allNovels.firstOrNull(),
    catalogNovels = (allNovels + remoteNovels)
        .distinctBy { it.id }
        .filter { it.readingProgress != null || it.bookshelf != null }
        .take(12)
)

class BerandaViewModel(
    private val catalogChanges: Flow<Pair<List<Novel>, List<Novel>>> =
        snapshotFlow { NovelRepository.visibleLocalNovels() to NovelRepository.remoteNovels }
) : ViewModel() {

    private val _uiState = MutableStateFlow(BerandaUiState())
    val uiState: StateFlow<BerandaUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            catalogChanges.collect { (all, remote) ->
                _uiState.value = buildBerandaState(all, remote)
            }
        }
    }
}
