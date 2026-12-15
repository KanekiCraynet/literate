package com.literate.novel.ui.viewmodel

import com.literate.novel.data.PrivacySettings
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
    fun `initial state comes from loaded settings and export data`() {
        val initial = PrivacySettings(profileVisibility = "Privat", showLibrary = true)
        val vm = viewModel(initial, export = { PrivasiExportData(name = "A", novelCount = 3) })
        assertEquals(initial, vm.uiState.value.settings)
        assertEquals("A", vm.uiState.value.exportData.name)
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
    fun `download dialog reloads export data`() {
        var name = "Old"
        val vm = viewModel(export = { PrivasiExportData(name = name) })
        name = "New"
        vm.onInfoDialogShown("download")
        assertEquals("New", vm.uiState.value.exportData.name)
    }

    @Test
    fun `refresh overwrites stale state and resets flags`() {
        var current = PrivacySettings(profileVisibility = "Publik")
        val vm = PrivasiViewModel(
            loadSettings = { current },
            saveSettings = {},
            loadExportData = { PrivasiExportData() }
        )
        vm.onSaveClick()
        vm.onInfoDialogShown("blocked")
        current = PrivacySettings(profileVisibility = "Privat", showLibrary = true)
        vm.onRefresh()
        assertEquals("Privat", vm.uiState.value.settings.profileVisibility)
        assertTrue(vm.uiState.value.settings.showLibrary)
        assertFalse(vm.uiState.value.isSaved)
        assertNull(vm.uiState.value.activeInfoDialog)
    }
}
