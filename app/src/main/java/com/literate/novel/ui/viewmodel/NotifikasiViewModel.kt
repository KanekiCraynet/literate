package com.literate.novel.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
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
 * The ViewModel is the writer of this screen's state. It talks to the
 * legacy singleton only through the injected [loadSettings] /
 * [saveSettings] / [syncSchedule] seams, so unit tests substitute fakes
 * and the singleton can be replaced behind the same seams later. The
 * singleton defaults are a strangler transition, not the target shape:
 * the end state is a repository interface behind these seams.
 * Permission requests stay in the composable: they need an Activity
 * result launcher, which is a UI concern, not state.
 */
data class NotifikasiUiState(
    val settings: NotificationSettings = NotificationSettings(),
    val showQuietTimeDialog: Boolean = false,
    val isSaved: Boolean = false
)

class NotifikasiViewModel(
    private val loadSettings: () -> NotificationSettings =
        { NovelRepository.notificationSettings },
    private val saveSettings: (NotificationSettings) -> Unit =
        { NovelRepository.updateNotificationSettings(it) },
    // No default: a ViewModel built without the scheduler would silently
    // skip schedule sync, so every construction site must supply it.
    private val syncSchedule: (NotificationSettings) -> Unit
) : ViewModel() {

    private val _uiState = MutableStateFlow(NotifikasiUiState(settings = loadSettings()))
    val uiState: StateFlow<NotifikasiUiState> = _uiState.asStateFlow()

    /**
     * The ViewModel is Activity-scoped (no NavHost yet), so it outlives
     * one visit to this screen while the settings can still change
     * elsewhere (cloud sync, account reset). The screen calls this on
     * entry so it never renders, or overwrites newer settings with, a
     * stale copy; transient flags reset like they did pre-ViewModel.
     */
    fun onRefresh() {
        _uiState.value = NotifikasiUiState(settings = loadSettings())
    }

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
        update { it }
        _uiState.update { it.copy(isSaved = true) }
    }

    // Every toggle persists immediately, matching the pre-ViewModel
    // behaviour; emailNotification is forced off, as before. The
    // transform runs inside StateFlow.update so concurrent events
    // cannot overwrite each other from the same stale copy; the
    // persisted value is the one the update actually produced.
    private fun update(transform: (NotificationSettings) -> NotificationSettings) {
        var updated: NotificationSettings? = null
        _uiState.update { state ->
            val next = transform(state.settings).copy(emailNotification = false)
            updated = next
            state.copy(settings = next, isSaved = false)
        }
        persist(checkNotNull(updated))
    }

    private fun persist(settings: NotificationSettings) {
        saveSettings(settings)
        syncSchedule(settings)
    }

    companion object {
        /** Manual DI: the screen supplies the Context-bound scheduler. */
        fun factory(syncSchedule: (NotificationSettings) -> Unit): ViewModelProvider.Factory =
            viewModelFactory {
                initializer { NotifikasiViewModel(syncSchedule = syncSchedule) }
            }
    }
}
