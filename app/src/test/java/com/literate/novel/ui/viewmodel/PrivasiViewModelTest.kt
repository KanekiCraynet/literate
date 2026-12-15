package com.literate.novel.ui.viewmodel

import com.literate.novel.data.BookshelfType
import com.literate.novel.data.ComicItem
import com.literate.novel.data.ComicType
import com.literate.novel.data.Novel
import com.literate.novel.data.PrivacySettings
import com.literate.novel.data.UserProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivasiViewModelTest {

    private fun viewModel(
        initial: PrivacySettings = PrivacySettings(),
        saved: MutableList<PrivacySettings> = mutableListOf(),
        export: () -> PrivasiExportData = { PrivasiExportData() }
    ) = PrivasiViewModel(
        loadSettings = { initial },
        saveSettings = { saved += it },
        loadExportData = export
    )

    @Test
    fun `initial state loads settings but not export data`() {
        val initial = PrivacySettings(profileVisibility = "Privat", showLibrary = true)
        var exportLoads = 0
        val vm = viewModel(initial, export = {
            exportLoads++
            PrivasiExportData(name = "A", email = "a@example.com", novelCount = 3)
        })
        assertEquals(initial, vm.uiState.value.settings)
        assertEquals(0, exportLoads)
        assertEquals(PrivasiExportData(), vm.uiState.value.exportData)
        assertFalse(vm.uiState.value.isSaved)
        assertNull(vm.uiState.value.activeInfoDialog)
    }

    @Test
    fun `visibility change updates state and persists immediately`() {
        val saved = mutableListOf<PrivacySettings>()
        val vm = viewModel(saved = saved)
        vm.onVisibilityChange("Privat")
        assertEquals("Privat", vm.uiState.value.settings.profileVisibility)
        assertEquals(1, saved.size)
        assertEquals("Privat", saved.single().profileVisibility)
    }

    @Test
    fun `toggles persist and untouched fields survive`() {
        val saved = mutableListOf<PrivacySettings>()
        val vm = viewModel(
            PrivacySettings(showRatingAndReview = false),
            saved = saved
        )
        vm.onShowLibraryChange(true)
        vm.onShowProgressChange(true)
        assertTrue(vm.uiState.value.settings.showLibrary)
        assertTrue(vm.uiState.value.settings.showReadingProgress)
        assertFalse(vm.uiState.value.settings.showRatingAndReview)
        assertEquals(2, saved.size)
        assertFalse(saved.last().showRatingAndReview)
    }

    @Test
    fun `save click persists current settings and sets saved flag`() {
        val saved = mutableListOf<PrivacySettings>()
        val vm = viewModel(PrivacySettings(showLibrary = true), saved = saved)
        vm.onSaveClick()
        assertTrue(vm.uiState.value.isSaved)
        assertEquals(1, saved.size)
        assertTrue(saved.single().showLibrary)
        vm.onShowLibraryChange(false)
        assertFalse(vm.uiState.value.isSaved)
    }

    @Test
    fun `info dialog shows and dismisses`() {
        val vm = viewModel()
        vm.onInfoDialogShown("policy")
        assertEquals("policy", vm.uiState.value.activeInfoDialog)
        vm.onInfoDialogDismissed()
        assertNull(vm.uiState.value.activeInfoDialog)
    }

    @Test
    fun `only download dialog loads export data, fresh on each open`() {
        var name = "Old"
        var exportLoads = 0
        val vm = viewModel(export = {
            exportLoads++
            PrivasiExportData(name = name)
        })
        vm.onInfoDialogShown("policy")
        assertEquals(0, exportLoads)
        assertEquals(PrivasiExportData(), vm.uiState.value.exportData)
        vm.onInfoDialogShown("download")
        assertEquals(1, exportLoads)
        assertEquals("Old", vm.uiState.value.exportData.name)
        name = "New"
        vm.onInfoDialogDismissed()
        vm.onInfoDialogShown("download")
        assertEquals(2, exportLoads)
        assertEquals("New", vm.uiState.value.exportData.name)
    }

    @Test
    fun `refresh overwrites stale state, resets flags, clears export data`() {
        var current = PrivacySettings(profileVisibility = "Publik")
        var exportLoads = 0
        val vm = PrivasiViewModel(
            loadSettings = { current },
            saveSettings = {},
            loadExportData = {
                exportLoads++
                PrivasiExportData(email = "a@example.com", bio = "bio")
            }
        )
        vm.onSaveClick()
        vm.onInfoDialogShown("download")
        assertEquals("a@example.com", vm.uiState.value.exportData.email)
        current = PrivacySettings(profileVisibility = "Privat", showLibrary = true)
        vm.onRefresh()
        assertEquals("Privat", vm.uiState.value.settings.profileVisibility)
        assertTrue(vm.uiState.value.settings.showLibrary)
        assertFalse(vm.uiState.value.isSaved)
        assertNull(vm.uiState.value.activeInfoDialog)
        // Refresh clears the snapshot without loading a new one.
        assertEquals(PrivasiExportData(), vm.uiState.value.exportData)
        assertEquals(1, exportLoads)
    }

    @Test
    fun `export builder sums comic shelves but de-duplicates titles`() {
        val profile = UserProfile(
            name = "A", username = "@a", email = "a@example.com", bio = "bio",
            totalCollections = 0, totalReading = 0, totalFinished = 0,
            favoriteGenres = emptyList()
        )
        fun novel(id: String, shelf: BookshelfType?) = Novel(
            id = id, title = "Novel $id", coverUrl = "", rating = 0.0,
            totalVotes = 0, status = "", chapters = 0, genres = emptyList(),
            author = "", originalLanguage = "", releaseYear = 0, synopsis = "",
            bookshelf = shelf
        )
        fun comic(id: String) = ComicItem(
            id = id, title = "Comic $id", type = ComicType.MANGA, path = "",
            coverUrl = "", status = "", genres = emptyList()
        )
        val data = buildPrivasiExportData(
            profile = profile,
            novels = listOf(
                novel("1", BookshelfType.WANT_TO_READ),
                novel("2", null),
                novel("3", BookshelfType.READ)
            ),
            // Comic "a" sits on two shelves: count sums both (4),
            // export titles list it once (3).
            comicShelves = listOf(
                listOf(comic("a"), comic("b")),
                listOf(comic("a"), comic("c"))
            )
        )
        assertEquals("A", data.name)
        assertEquals("a@example.com", data.email)
        assertEquals(2, data.novelCount)
        assertEquals(listOf("Novel 1", "Novel 3"), data.novelTitles)
        assertEquals(4, data.comicCount)
        assertEquals(listOf("Comic a", "Comic b", "Comic c"), data.comicTitles)
    }
}
