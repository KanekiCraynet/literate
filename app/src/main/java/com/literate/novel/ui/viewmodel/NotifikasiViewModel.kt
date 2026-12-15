package com.literate.novel.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.literate.novel.data.NotificationSettings
import com.literate.novel.data.NovelRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Pilot screen for the singleton-to-ViewModel migration
 * (see docs/architecture.md, "UI state pattern").
 *
 * The ViewModel is the single writer of this screen's state. It talks to
 * the legacy singleton only through the injected [loadSettings] /
 * [saveSettings] / [syncSchedule] seams, so unit tests substitute fakes
 * and the singleton can be replaced behind the same seams later.
 * Permission requests stay in the composable: they need an Activity
 * result launcher, which is a UI concern, not state.
 */
data class NotifikasiUiState(
    val settings: NotificationSettings = NotificationSettings(),
    val showQuietTimeDialog: Boolean = false,
    val isSaved: Boolean = false
)

class NotifikasiViewModel(
    loadSettings: () -> NotificationSettings = { NovelRepository.notificationSettings },
    private val saveSettings: (NotificationSettings) -> Unit =
        { NovelRepository.updateNotificationSettings(it) },
    // No default: a ViewModel built without the scheduler would silently
    // skip schedule sync, so every construction site must supply it.
    private val syncSchedule: (NotificationSettings) -> Unit
) : ViewModel() {

    private val _uiState = MutableStateFlow(NotifikasiUiState(settings = loadSettings()))
    val uiState: StateFlow<NotifikasiUiState> = _uiState.asStateFlow()

    fun onAppNotificationChange(enabled: Boolean) = update { it.copy(appNotification = enabled) }
    fun onNewChapterChange(enabled: Boolean) = update { it.copy(newChapter = enabled) }
    fun onNovelRecommendationChange(enabled: Boolean) =
        update { it.copy(novelRecommendation = enabled) }
    fun onReadingReminderChange(enabled: Boolean) = update { it.copy(readingReminder = enabled) }
    fun onAppUpdateChange(enabled: Boolean) = update { it.copy(appUpdate = enabled) }
    fun onQuietTimeEnabledChange(enabled: Boolean) = update { it.copy(quietTimeEnabled = enabled) }

    fun onQuietTimeRangeSelected(range: String) {
        update { it.copy(quietTimeRange = range) }
        _uiState.update { it.copy(showQuietTimeDialog = false) }
    }

    fun onQuietTimeDialogShown() = _uiState.update { it.copy(showQuietTimeDialog = true) }
    fun onQuietTimeDialogDismissed() = _uiState.update { it.copy(showQuietTimeDialog = false) }

    /** Explicit save button: same persistence as a toggle, plus the saved flag. */
    fun onSaveClick() {
        persist(_uiState.value.settings)
        _uiState.update { it.copy(isSaved = true) }
    }

    // Every toggle persists immediately, matching the pre-ViewModel
    // behaviour; emailNotification is forced off, as before.
    private fun update(transform: (NotificationSettings) -> NotificationSettings) {
        val updated = transform(_uiState.value.settings).copy(emailNotification = false)
        _uiState.update { it.copy(settings = updated, isSaved = false) }
        persist(updated)
    }

    private fun persist(settings: NotificationSettings) {
        saveSettings(settings)
        syncSchedule(settings)
    }

    companion object {
        /** Manual DI: the screen supplies the Context-bound scheduler. */
        fun factory(syncSchedule: (NotificationSettings) -> Unit): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    NotifikasiViewModel(syncSchedule = syncSchedule) as T
            }
    }
}
