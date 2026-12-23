package com.literate.novel.ui.viewmodel

import com.literate.novel.data.ReaderPrefs
import com.literate.novel.data.WordReplaceRule
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Reader chrome/settings/word-rule events, extracted from
 * ReaderViewModel (1,154 LOC, review 23 Dec 2026). A plain class,
 * not a singleton: the ViewModel owns one instance bound to its
 * own state flow and injected persistence seams, and delegates, so
 * every screen call site and saved preference stays identical.
 */
class ReaderSettingsController(
    private val novelId: String,
    private val _uiState: MutableStateFlow<ReaderUiState>,
    private val saveReaderPrefs: (ReaderPrefs) -> Unit,
    private val saveWordReplacements: (String, List<WordReplaceRule>) -> Unit
) {
    fun onFullscreenChange(fullscreen: Boolean) =
        _uiState.update { it.copy(isFullscreen = fullscreen) }

    fun onToggleFullscreen() = _uiState.update {
        it.copy(isFullscreen = !it.isFullscreen)
    }

    /** Back exits fullscreen first; true when handled here. */
    fun onBackPressed(): Boolean {
        if (!_uiState.value.isFullscreen) return false
        _uiState.update { it.copy(isFullscreen = false) }
        return true
    }

    fun onSettingsDialogShown() = _uiState.update {
        it.copy(showSettingsDialog = true)
    }

    fun onSettingsDialogDismissed() = _uiState.update {
        it.copy(showSettingsDialog = false)
    }

    fun onChapterListDialogShown() = _uiState.update {
        it.copy(showChapterListDialog = true, chapterQuery = "")
    }

    fun onChapterListDialogDismissed() = _uiState.update {
        it.copy(showChapterListDialog = false)
    }

    fun onWordReplaceDialogShown() = _uiState.update {
        it.copy(
            showWordReplaceDialog = true,
            wordFrom = "",
            wordTo = "",
            wordWholeWordOnly = true
        )
    }

    fun onWordReplaceDialogDismissed() = _uiState.update {
        it.copy(showWordReplaceDialog = false)
    }

    fun onChapterQueryChange(query: String) =
        _uiState.update { it.copy(chapterQuery = query) }

    private fun savePrefs(state: ReaderUiState) {
        saveReaderPrefs(
            ReaderPrefs(
                themeName = state.themeName,
                fontSizeSp = state.fontSizeSp,
                lineHeightMultiplier = state.lineHeightMultiplier,
                useSerifFont = state.useSerifFont
            )
        )
    }

    fun onThemeSelected(themeName: String) {
        _uiState.update {
            it.copy(themeName = normalizeReaderThemeName(themeName))
        }
        savePrefs(_uiState.value)
    }

    fun onFontSizeDecrease() {
        if (_uiState.value.fontSizeSp <= 13) return
        _uiState.update { it.copy(fontSizeSp = it.fontSizeSp - 1) }
        savePrefs(_uiState.value)
    }

    fun onFontSizeIncrease() {
        if (_uiState.value.fontSizeSp >= 24) return
        _uiState.update { it.copy(fontSizeSp = it.fontSizeSp + 1) }
        savePrefs(_uiState.value)
    }

    fun onSerifFontSelected(useSerif: Boolean) {
        _uiState.update { it.copy(useSerifFont = useSerif) }
        savePrefs(_uiState.value)
    }

    fun onLineHeightSelected(multiplier: Float) {
        _uiState.update { it.copy(lineHeightMultiplier = multiplier) }
        savePrefs(_uiState.value)
    }

    fun onWordFromChange(value: String) =
        _uiState.update { it.copy(wordFrom = value) }

    fun onWordToChange(value: String) =
        _uiState.update { it.copy(wordTo = value) }

    fun onWordWholeWordChange(value: Boolean) =
        _uiState.update { it.copy(wordWholeWordOnly = value) }

    /** Add or replace a word rule, as before. */
    fun onAddWordRuleClick() {
        val state = _uiState.value
        val cleanFrom = state.wordFrom.trim()
        val cleanTo = state.wordTo.trim()
        if (cleanFrom.isEmpty() || cleanTo.isEmpty()) return
        val updated = state.wordRules.filterNot {
            it.from.equals(cleanFrom, ignoreCase = true)
        } + WordReplaceRule(
            from = cleanFrom,
            to = cleanTo,
            wholeWord = state.wordWholeWordOnly
        )
        _uiState.update {
            it.copy(wordRules = updated, wordFrom = "", wordTo = "")
        }
        saveWordReplacements(novelId, updated)
    }

    fun onRemoveWordRuleClick(index: Int) {
        val updated = _uiState.value.wordRules
            .filterIndexed { i, _ -> i != index }
        _uiState.update { it.copy(wordRules = updated) }
        saveWordReplacements(novelId, updated)
    }
}
