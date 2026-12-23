package com.literate.novel.ui.viewmodel

import com.literate.novel.data.ReaderPrefs
import com.literate.novel.data.WordReplaceRule
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression for extracting ReaderSettingsController from
 * ReaderViewModel (review 23 Dec 2026): font bounds, theme
 * normalization, word-rule add/replace/remove, dialog flags, and
 * preference saving must behave exactly as the ViewModel did.
 */
class ReaderSettingsControllerTest {

    private val savedPrefs = mutableListOf<ReaderPrefs>()
    private val savedRules =
        mutableListOf<Pair<String, List<WordReplaceRule>>>()
    private val state = MutableStateFlow(
        ReaderUiState(
            data = ReaderData(novel = null),
            currentChapterNumber = 1,
            fontSizeSp = 16
        )
    )
    private val controller = ReaderSettingsController(
        novelId = "novel-1",
        _uiState = state,
        saveReaderPrefs = { savedPrefs += it },
        saveWordReplacements = { id, rules -> savedRules += id to rules }
    )

    @Test
    fun `font size stays within 13 to 24 and saves prefs`() {
        repeat(20) { controller.onFontSizeDecrease() }
        assertEquals(13, state.value.fontSizeSp)
        repeat(20) { controller.onFontSizeIncrease() }
        assertEquals(24, state.value.fontSizeSp)
        assertEquals(24, savedPrefs.last().fontSizeSp)
    }

    @Test
    fun `theme serif and line height save normalized prefs`() {
        controller.onThemeSelected("sepia")
        assertEquals(
            normalizeReaderThemeName("sepia"), state.value.themeName
        )
        controller.onSerifFontSelected(true)
        controller.onLineHeightSelected(2.0f)
        val prefs = savedPrefs.last()
        assertTrue(prefs.useSerifFont)
        assertEquals(2.0f, prefs.lineHeightMultiplier)
        assertEquals(state.value.themeName, prefs.themeName)
    }

    @Test
    fun `word rules add replace case-insensitively and remove`() {
        controller.onWordReplaceDialogShown()
        assertTrue(state.value.showWordReplaceDialog)
        controller.onWordFromChange("  Dragon ")
        controller.onWordToChange(" Naga ")
        controller.onWordWholeWordChange(false)
        controller.onAddWordRuleClick()
        assertEquals(
            listOf(WordReplaceRule("Dragon", "Naga", false)),
            state.value.wordRules
        )
        assertEquals("", state.value.wordFrom)
        // Same word, different case: replaces, never duplicates.
        controller.onWordFromChange("dragon")
        controller.onWordToChange("Naga Agung")
        controller.onAddWordRuleClick()
        assertEquals(
            listOf(WordReplaceRule("dragon", "Naga Agung", false)),
            state.value.wordRules
        )
        assertEquals("novel-1", savedRules.last().first)
        controller.onRemoveWordRuleClick(0)
        assertTrue(state.value.wordRules.isEmpty())
        // Blank rule is ignored.
        controller.onWordFromChange(" ")
        controller.onWordToChange("x")
        controller.onAddWordRuleClick()
        assertTrue(state.value.wordRules.isEmpty())
    }

    @Test
    fun `back exits fullscreen first and dialogs toggle`() {
        assertTrue(state.value.isFullscreen)
        assertTrue(controller.onBackPressed())
        assertFalse(state.value.isFullscreen)
        assertFalse(controller.onBackPressed())
        controller.onToggleFullscreen()
        assertTrue(state.value.isFullscreen)
        controller.onSettingsDialogShown()
        assertTrue(state.value.showSettingsDialog)
        controller.onSettingsDialogDismissed()
        assertFalse(state.value.showSettingsDialog)
        controller.onChapterQueryChange("bab")
        controller.onChapterListDialogShown()
        assertTrue(state.value.showChapterListDialog)
        assertEquals("", state.value.chapterQuery)
    }
}
