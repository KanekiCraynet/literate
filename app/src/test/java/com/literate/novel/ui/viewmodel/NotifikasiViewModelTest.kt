package com.literate.novel.ui.viewmodel

import com.literate.novel.data.NotificationSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotifikasiViewModelTest {

    private fun viewModel(
        initial: NotificationSettings = NotificationSettings(),
        saved: MutableList<NotificationSettings> = mutableListOf(),
        synced: MutableList<NotificationSettings> = mutableListOf()
    ) = NotifikasiViewModel(
        loadSettings = { initial },
        saveSettings = { saved += it },
        syncSchedule = { synced += it }
    )

    @Test
    fun `initial state comes from loaded settings`() {
        val initial = NotificationSettings(newChapter = false, quietTimeRange = "21.00 – 06.00")
        val vm = viewModel(initial)
        assertEquals(initial, vm.uiState.value.settings)
        assertFalse(vm.uiState.value.isSaved)
        assertFalse(vm.uiState.value.showQuietTimeDialog)
    }

    @Test
    fun `toggle updates state, persists and syncs immediately`() {
        val saved = mutableListOf<NotificationSettings>()
        val synced = mutableListOf<NotificationSettings>()
        val vm = viewModel(saved = saved, synced = synced)
        vm.onNewChapterChange(false)
        assertFalse(vm.uiState.value.settings.newChapter)
        assertEquals(1, saved.size)
        assertFalse(saved.single().newChapter)
        assertEquals(saved, synced)
    }

    @Test
    fun `toggle forces email notification off, as before`() {
        val saved = mutableListOf<NotificationSettings>()
        val vm = viewModel(
            initial = NotificationSettings(emailNotification = true),
            saved = saved
        )
        vm.onAppUpdateChange(false)
        assertFalse(saved.single().emailNotification)
    }

    @Test
    fun `untouched fields survive a toggle`() {
        val vm = viewModel(NotificationSettings(reviewReply = false))
        vm.onReadingReminderChange(false)
        assertFalse(vm.uiState.value.settings.reviewReply)
        assertFalse(vm.uiState.value.settings.readingReminder)
    }

    @Test
    fun `quiet time selection persists and closes dialog`() {
        val saved = mutableListOf<NotificationSettings>()
        val vm = viewModel(saved = saved)
        vm.onQuietTimeDialogShown()
        assertTrue(vm.uiState.value.showQuietTimeDialog)
        vm.onQuietTimeRangeSelected("23.00 – 07.00")
        assertEquals("23.00 – 07.00", vm.uiState.value.settings.quietTimeRange)
        assertFalse(vm.uiState.value.showQuietTimeDialog)
        assertEquals("23.00 – 07.00", saved.single().quietTimeRange)
    }

    @Test
    fun `save click sets saved flag and next toggle clears it`() {
        val vm = viewModel()
        vm.onSaveClick()
        assertTrue(vm.uiState.value.isSaved)
        vm.onAppNotificationChange(false)
        assertFalse(vm.uiState.value.isSaved)
        assertFalse(vm.uiState.value.settings.appNotification)
    }

    @Test
    fun `save click forces email notification off and syncs, as before`() {
        val saved = mutableListOf<NotificationSettings>()
        val synced = mutableListOf<NotificationSettings>()
        val vm = viewModel(
            initial = NotificationSettings(emailNotification = true),
            saved = saved,
            synced = synced
        )
        vm.onSaveClick()
        assertFalse(vm.uiState.value.settings.emailNotification)
        assertFalse(saved.single().emailNotification)
        assertEquals(saved, synced)
        assertTrue(vm.uiState.value.isSaved)
    }

    @Test
    fun `refresh reloads settings changed elsewhere and resets flags`() {
        var current = NotificationSettings(newChapter = true)
        val vm = NotifikasiViewModel(
            loadSettings = { current },
            saveSettings = {},
            syncSchedule = {}
        )
        vm.onQuietTimeDialogShown()
        vm.onSaveClick()
        // Cloud sync changes the underlying settings while the
        // Activity-scoped ViewModel keeps its first copy.
        current = NotificationSettings(newChapter = false, quietTimeRange = "22.00 – 05.00")
        vm.onRefresh()
        assertEquals(current, vm.uiState.value.settings)
        assertFalse(vm.uiState.value.showQuietTimeDialog)
        assertFalse(vm.uiState.value.isSaved)
    }
}
