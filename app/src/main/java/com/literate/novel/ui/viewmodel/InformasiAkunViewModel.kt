package com.literate.novel.ui.viewmodel

import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.literate.novel.data.AppSettings
import com.literate.novel.data.GuestStorage
import com.literate.novel.data.LiterateCache
import com.literate.novel.data.NovelRepository
import com.literate.novel.data.ReaderPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings screen in the singleton-to-ViewModel migration (see
 * docs/architecture.md, "UI state pattern"). Owns reader prefs,
 * dialog visibility and cache-size state; app settings arrive via
 * the snapshot seam and every change persists through the same
 * repository call the screen made before. Platform effects stay in
 * the composable: update check and the font file picker need a
 * Context, and the picked font is reported back via
 * [onCustomFontInstalled].
 */
data class InformasiAkunUiState(
    val appSettings: AppSettings = AppSettings(),
    val readerPrefs: ReaderPrefs = ReaderPrefs(),
    val isSaved: Boolean = false,
    val showFontDialog: Boolean = false,
    val showTextSizeDialog: Boolean = false,
    val cacheSizeText: String = "Menghitung..."
) {
    val fontLabel: String
        get() = when (appSettings.readerFontStyle) {
            "CUSTOM" -> appSettings.customFontName.ifBlank { "Kustom" }
            "SERIF" -> "Serif"
            "MONO" -> "Monospace"
            else -> "Sans-Serif"
        }

    val spacingLabel: String
        get() = when (readerPrefs.lineHeightMultiplier) {
            1.4f -> "Rapat"
            2.0f -> "Lega"
            else -> "Normal"
        }
}

class InformasiAkunViewModel(
    private val appSettingsChanges: Flow<AppSettings> =
        snapshotFlow { NovelRepository.appSettings },
    private val updateAppSettings: (AppSettings) -> Unit =
        { NovelRepository.updateAppSettings(it) },
    private val loadReaderPrefs: () -> ReaderPrefs =
        { GuestStorage.loadReaderPrefs() },
    private val saveReaderPrefs: (ReaderPrefs) -> Unit =
        { GuestStorage.saveReaderPrefs(it) },
    private val formattedCacheSize: suspend () -> String = {
        withContext(Dispatchers.IO) { LiterateCache.getFormattedCacheSize() }
    },
    private val clearCache: suspend () -> Unit = {
        withContext(Dispatchers.IO) { LiterateCache.clearAll() }
    }
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        InformasiAkunUiState(readerPrefs = loadReaderPrefs())
    )
    val uiState: StateFlow<InformasiAkunUiState> = _uiState.asStateFlow()

    private var cacheGeneration = 0

    init {
        viewModelScope.launch {
            appSettingsChanges.collect { settings ->
                _uiState.update { it.copy(appSettings = settings) }
            }
        }
    }

    /**
     * Activity-scoped, so it outlives one visit; the screen calls
     * this on entry so prefs reload and transient flags reset like
     * the old remember state did when the screen was disposed.
     */
    fun onRefresh() {
        _uiState.update {
            it.copy(
                readerPrefs = loadReaderPrefs(),
                isSaved = false,
                showFontDialog = false,
                showTextSizeDialog = false,
                cacheSizeText = "Menghitung..."
            )
        }
        val generation = ++cacheGeneration
        viewModelScope.launch {
            val size = formattedCacheSize()
            // A clear (or newer refresh) that landed meanwhile
            // wins over this pre-clear measurement.
            if (generation == cacheGeneration) {
                _uiState.update { it.copy(cacheSizeText = size) }
            }
        }
    }

    /** Every toggle persists immediately, as before the ViewModel. */
    fun onAppSettingsChange(transform: (AppSettings) -> AppSettings) {
        updateAppSettings(transform(_uiState.value.appSettings))
        _uiState.update { it.copy(isSaved = false) }
    }

    fun onFontDialogShown() =
        _uiState.update { it.copy(showFontDialog = true) }

    fun onFontDialogDismissed() =
        _uiState.update { it.copy(showFontDialog = false) }

    fun onTextSizeDialogShown() =
        _uiState.update { it.copy(showTextSizeDialog = true) }

    fun onTextSizeDialogDismissed() =
        _uiState.update { it.copy(showTextSizeDialog = false) }

    fun onFontStyleSelected(key: String) {
        updateAppSettings(
            _uiState.value.appSettings.copy(readerFontStyle = key)
        )
        val updated = _uiState.value.readerPrefs.copy(
            useSerifFont = key == "SERIF"
        )
        _uiState.update { it.copy(readerPrefs = updated, showFontDialog = false) }
        saveReaderPrefs(updated)
    }

    fun onCustomFontInstalled(fileName: String, path: String) {
        updateAppSettings(
            _uiState.value.appSettings.copy(
                customFontName = fileName,
                customFontPath = path,
                readerFontStyle = "CUSTOM"
            )
        )
    }

    fun onFontSizeStep(delta: Int) {
        val current = _uiState.value.readerPrefs
        val next = current.fontSizeSp + delta
        if (next !in 13..24) return
        val updated = current.copy(fontSizeSp = next)
        _uiState.update { it.copy(readerPrefs = updated) }
        saveReaderPrefs(updated)
    }

    fun onLineHeightSelected(multiplier: Float) {
        val updated = _uiState.value.readerPrefs.copy(
            lineHeightMultiplier = multiplier
        )
        _uiState.update { it.copy(readerPrefs = updated) }
        saveReaderPrefs(updated)
    }

    fun onClearCacheClick(onCleared: () -> Unit) {
        cacheGeneration++
        viewModelScope.launch {
            clearCache()
            _uiState.update { it.copy(cacheSizeText = "0 B") }
            onCleared()
        }
    }

    /** Explicit save button: re-persists both stores, as before. */
    fun onSaveClick() {
        updateAppSettings(_uiState.value.appSettings)
        saveReaderPrefs(_uiState.value.readerPrefs)
        _uiState.update { it.copy(isSaved = true) }
    }
}
