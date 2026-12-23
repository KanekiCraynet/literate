package com.literate.novel.ui.viewmodel

import android.net.Uri
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.literate.novel.data.NovelRepository
import com.literate.novel.data.ProfileMusicTrack
import com.literate.novel.data.SupabaseSync
import com.literate.novel.data.UserProfile
import com.literate.novel.data.bioError
import com.literate.novel.data.fullNameError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.literate.novel.core.AppLog

/**
 * Edit-profile screen in the singleton-to-ViewModel migration
 * (see docs/architecture.md, "UI state pattern"). Profile and
 * Google-link state change while the screen is visible (cloud
 * sync, identity refresh), so the default [profileChanges] seam
 * bridges the singletons' snapshot state into a Flow; collection
 * is gated to entry/dispose and the initial emission is the
 * entry reload.
 *
 * The field-edit dialog's whole state machine lives here:
 * debounced username availability, cooldown, validation and the
 * async username/email submits, plus Google unbind. Platform
 * effects stay in the composable: photo pickers, the crop
 * dialog, clipboard and bitmap decoding; only their results
 * arrive as events. One-shot messages go through the callback
 * the composable passes to the event, as pre-ViewModel.
 */
enum class EditProfileField {
    NAME,
    USERNAME,
    BIO,
    EMAIL
}

data class EditProfilData(
    val profile: UserProfile = UserProfile("", "", "", "", 0, 0, 0, emptyList()),
    val avatarImagePath: String = "",
    val bannerImagePath: String = "",
    val avatarColor: Long = 0xFF1F1E2E,
    val bannerColor: Long = 0xFF2B2D31L,
    val avatarText: String = "G",
    val profileMusic: ProfileMusicTrack? = null,
    val savedMusicTracks: List<ProfileMusicTrack> = emptyList(),
    val isGoogleLinked: Boolean = false,
    val linkedGoogleEmail: String = ""
)

data class EditProfilUiState(
    val data: EditProfilData = EditProfilData(),
    val editingField: EditProfileField? = null,
    val fieldValue: String = "",
    val fieldError: String? = null,
    val isCheckingUsername: Boolean = false,
    val isSubmittingEmail: Boolean = false,
    val isUsernameAvailable: Boolean? = null,
    val usernameCooldownDays: Int = 0,
    val showUnbindGoogleDialog: Boolean = false,
    val isUnbindingGoogle: Boolean = false,
    val showPhotoOptionsDialog: Boolean = false,
    val showBannerOptionsDialog: Boolean = false,
    val showMusicPicker: Boolean = false,
    val trimmingTrack: ProfileMusicTrack? = null,
    val pendingCrop: Pair<Uri, Boolean>? = null
)

class EditProfilViewModel(
    private val profileChanges: Flow<EditProfilData> = snapshotFlow {
        EditProfilData(
            profile = NovelRepository.userProfile,
            avatarImagePath = NovelRepository.avatarImagePath,
            bannerImagePath = NovelRepository.bannerImagePath,
            avatarColor = NovelRepository.avatarColor,
            bannerColor = NovelRepository.bannerColor,
            avatarText = NovelRepository.avatarText,
            profileMusic = NovelRepository.profileMusic,
            savedMusicTracks = NovelRepository.savedMusicTracks,
            isGoogleLinked = SupabaseSync.isGoogleLinked,
            linkedGoogleEmail = SupabaseSync.linkedGoogleEmail
        )
    },
    private val refreshAuthIdentities: suspend () -> Unit =
        { SupabaseSync.refreshAuthIdentities() },
    private val updateProfile: (
        name: String, username: String, email: String, bio: String
    ) -> Unit = { name, username, email, bio ->
        NovelRepository.updateUserProfile(name, username, email, bio)
    },
    private val updateAvatar: (label: String, colorHex: Long) -> Unit =
        { label, color -> NovelRepository.updateAvatar(label, color) },
    private val updateAvatarImage: (String) -> Unit =
        { NovelRepository.updateProfileAvatarImage(it) },
    private val updateBannerImage: (String) -> Unit =
        { NovelRepository.updateProfileBannerImage(it) },
    private val updateBannerColor: (Long) -> Unit =
        { NovelRepository.updateProfileBannerColor(it) },
    private val setProfileMusic: (ProfileMusicTrack?) -> Unit =
        { NovelRepository.setProfileMusicTrack(it) },
    private val usernameCooldownDays: () -> Int =
        { NovelRepository.getRemainingUsernameCooldownDays() },
    private val checkUsernameAvailable: suspend (String) -> Result<Boolean> =
        { SupabaseSync.checkUsernameAvailable(it, excludeSelf = true) },
    private val requestEmailChange: suspend (String) -> Result<String> =
        { SupabaseSync.requestEmailChange(it) },
    private val hasSession: () -> Boolean = { SupabaseSync.hasSession },
    private val unbindGoogle: suspend () -> Result<String> =
        { SupabaseSync.unbindGoogleIdentity() },
    private val isValidEmail: (String) -> Boolean = {
        android.util.Patterns.EMAIL_ADDRESS.matcher(it).matches()
    }
) : ViewModel() {

    private val _uiState = MutableStateFlow(EditProfilUiState())
    val uiState: StateFlow<EditProfilUiState> = _uiState.asStateFlow()

    private var collectJob: Job? = null
    private var usernameCheckJob: Job? = null
    private var submitJob: Job? = null
    private var fieldSubmitGeneration = 0

    fun onEntry() {
        if (collectJob?.isActive == true) return
        collectJob = viewModelScope.launch {
            profileChanges.collect { data ->
                _uiState.update { it.copy(data = data) }
            }
        }
        viewModelScope.launch {
            try {
                refreshAuthIdentities()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.swallowed("EditProfilViewModel", e)
            }
        }
    }

    /** Dispose resets transient state like the old remember reset. */
    fun onLeave() {
        collectJob?.cancel()
        collectJob = null
        usernameCheckJob?.cancel()
        submitJob?.cancel()
        _uiState.update {
            EditProfilUiState(data = it.data)
        }
    }

    // --- field editing -----------------------------------------
    fun onFieldOpened(field: EditProfileField) {
        val data = _uiState.value.data
        val profile = data.profile
        val initial = when (field) {
            EditProfileField.NAME -> profile.name
            EditProfileField.USERNAME -> profile.username.removePrefix("@")
            EditProfileField.BIO -> profile.bio
            EditProfileField.EMAIL -> profile.email
        }
        usernameCheckJob?.cancel()
        _uiState.update {
            it.copy(
                editingField = field,
                fieldValue = initial,
                fieldError = null,
                isCheckingUsername = false,
                isSubmittingEmail = false,
                isUsernameAvailable = null,
                usernameCooldownDays = if (field == EditProfileField.USERNAME) {
                    usernameCooldownDays()
                } else 0
            )
        }
    }

    fun onFieldDismissed() {
        // Dismissing cancels an in-flight username/email submit:
        // its success path must not apply an edit the user
        // cancelled. The generation guard also drops a
        // completion that ignores cancellation.
        fieldSubmitGeneration++
        submitJob?.cancel()
        usernameCheckJob?.cancel()
        _uiState.update {
            it.copy(
                editingField = null,
                fieldError = null,
                isCheckingUsername = false,
                isSubmittingEmail = false,
                isUsernameAvailable = null
            )
        }
    }

    fun onFieldValueChange(value: String) {
        val state = _uiState.value
        val field = state.editingField ?: return
        // Editing after submitting abandons the in-flight
        // submit for the old value.
        fieldSubmitGeneration++
        submitJob?.cancel()
        val next = if (field == EditProfileField.USERNAME) {
            value.replace(" ", "").lowercase()
        } else value
        _uiState.update {
            it.copy(
                fieldValue = next,
                fieldError = null,
                // An abandoned submit must not leave the
                // dialog buttons disabled.
                isSubmittingEmail = false,
                isCheckingUsername = if (field == EditProfileField.USERNAME) {
                    it.isCheckingUsername
                } else false
            )
        }
        if (field != EditProfileField.USERNAME) return
        usernameCheckJob?.cancel()
        val clean = next.trim().removePrefix("@").lowercase()
        val current = state.data.profile.username.removePrefix("@")
        if (clean.length < 3 ||
            clean.equals(current, ignoreCase = true) ||
            state.usernameCooldownDays > 0
        ) {
            _uiState.update {
                it.copy(isCheckingUsername = false, isUsernameAvailable = null)
            }
            return
        }
        _uiState.update {
            it.copy(isCheckingUsername = true, isUsernameAvailable = null)
        }
        usernameCheckJob = viewModelScope.launch {
            delay(350)
            val result = checkUsernameAvailable(clean)
            _uiState.update {
                it.copy(
                    isCheckingUsername = false,
                    isUsernameAvailable = result.getOrNull()
                )
            }
        }
    }

    fun onFieldSubmitted(onMessage: (String) -> Unit) {
        val state = _uiState.value
        val field = state.editingField ?: return
        val profile = state.data.profile
        val trimmed = state.fieldValue.trim()
        when (field) {
            EditProfileField.NAME -> {
                if (trimmed.isBlank()) {
                    setFieldError("Nama tidak boleh kosong.")
                    return
                }
                // Same cap the database enforces; without this
                // the edit saves locally but every profile push
                // fails and a later pull restores the old name.
                fullNameError(trimmed)?.let {
                    setFieldError(it)
                    return
                }
                updateProfile(trimmed, profile.username, profile.email, profile.bio)
                val initialChar = trimmed.take(1).uppercase().ifBlank { "G" }
                updateAvatar(initialChar, state.data.avatarColor)
                onMessage("Nama diperbarui!")
                onFieldDismissed()
            }
            EditProfileField.USERNAME -> {
                val clean = trimmed.removePrefix("@").lowercase()
                val current = profile.username.removePrefix("@")
                if (clean.length < 3) {
                    setFieldError("Username minimal 3 karakter.")
                    return
                }
                if (clean.equals(current, ignoreCase = true)) {
                    onFieldDismissed()
                    return
                }
                if (state.usernameCooldownDays > 0) {
                    setFieldError(
                        "Username baru bisa diganti lagi dalam " +
                            "${state.usernameCooldownDays} hari."
                    )
                    return
                }
                _uiState.update { it.copy(isCheckingUsername = true) }
                val generation = ++fieldSubmitGeneration
                submitJob = viewModelScope.launch {
                    val result = checkUsernameAvailable(clean)
                    if (generation != fieldSubmitGeneration) return@launch
                    _uiState.update { it.copy(isCheckingUsername = false) }
                    if (result.getOrNull() != true) {
                        setFieldError(
                            result.exceptionOrNull()?.message
                                ?: "Username sudah dipakai, pilih username lain."
                        )
                    } else {
                        updateProfile(
                            profile.name, "@$clean", profile.email, profile.bio
                        )
                        onMessage("Nama pengguna diperbarui!")
                        onFieldDismissed()
                    }
                }
            }
            EditProfileField.BIO -> {
                bioError(trimmed)?.let {
                    setFieldError(it)
                    return
                }
                updateProfile(profile.name, profile.username, profile.email, trimmed)
                onMessage("Bio diperbarui!")
                onFieldDismissed()
            }
            EditProfileField.EMAIL -> {
                val cleanNewEmail = trimmed.lowercase()
                if (!isValidEmail(cleanNewEmail)) {
                    setFieldError("Format email tidak valid.")
                    return
                }
                if (cleanNewEmail.equals(profile.email.trim(), ignoreCase = true)) {
                    onFieldDismissed()
                    return
                }
                if (!hasSession()) {
                    setFieldError(
                        "Masuk ke akun terlebih dahulu untuk mengganti email."
                    )
                    return
                }
                _uiState.update {
                    it.copy(isSubmittingEmail = true, fieldError = null)
                }
                val generation = ++fieldSubmitGeneration
                submitJob = viewModelScope.launch {
                    val result = requestEmailChange(cleanNewEmail)
                    if (generation != fieldSubmitGeneration) return@launch
                    _uiState.update { it.copy(isSubmittingEmail = false) }
                    result.onSuccess { message ->
                        onFieldDismissed()
                        onMessage(message)
                    }.onFailure { error ->
                        setFieldError(
                            error.message
                                ?: "Gagal mengirim verifikasi ke email baru."
                        )
                    }
                }
            }
        }
    }

    private fun setFieldError(message: String) =
        _uiState.update { it.copy(fieldError = message) }

    // --- Google unbind -----------------------------------------
    fun onGoogleRowClicked(onMessage: (String) -> Unit) {
        if (_uiState.value.data.isGoogleLinked) {
            _uiState.update { it.copy(showUnbindGoogleDialog = true) }
        } else {
            onMessage("Tidak ada akun Google yang tertaut.")
        }
    }

    fun onUnbindDismissed() {
        if (!_uiState.value.isUnbindingGoogle) {
            _uiState.update { it.copy(showUnbindGoogleDialog = false) }
        }
    }

    fun onUnbindConfirmed(onMessage: (String) -> Unit) {
        _uiState.update { it.copy(isUnbindingGoogle = true) }
        submitJob = viewModelScope.launch {
            val result = unbindGoogle()
            _uiState.update {
                it.copy(
                    isUnbindingGoogle = false,
                    showUnbindGoogleDialog = false
                )
            }
            result.onSuccess { onMessage(it) }
                .onFailure {
                    onMessage(it.message ?: "Gagal melepas akun Google.")
                }
        }
    }

    // --- photo / banner ----------------------------------------
    fun onPhotoOptionsShown() =
        _uiState.update { it.copy(showPhotoOptionsDialog = true) }

    fun onPhotoOptionsDismissed() =
        _uiState.update { it.copy(showPhotoOptionsDialog = false) }

    fun onBannerOptionsShown() =
        _uiState.update { it.copy(showBannerOptionsDialog = true) }

    fun onBannerOptionsDismissed() =
        _uiState.update { it.copy(showBannerOptionsDialog = false) }

    fun onAvatarColorSelected(colorHex: Long, onMessage: (String) -> Unit) {
        updateAvatarImage("")
        val initialChar = _uiState.value.data.profile.name
            .trim().take(1).uppercase().ifBlank { "G" }
        updateAvatar(initialChar, colorHex)
        _uiState.update { it.copy(showPhotoOptionsDialog = false) }
        onMessage("Warna avatar diperbarui!")
    }

    fun onAvatarPhotoRemoved(onMessage: (String) -> Unit) {
        updateAvatarImage("")
        _uiState.update { it.copy(showPhotoOptionsDialog = false) }
        onMessage("Foto profil dihapus.")
    }

    fun onBannerColorSelected(colorHex: Long, onMessage: (String) -> Unit) {
        updateBannerColor(colorHex)
        _uiState.update { it.copy(showBannerOptionsDialog = false) }
        onMessage("Warna banner diperbarui.")
    }

    fun onCropRequested(uri: Uri, isAvatar: Boolean) =
        _uiState.update { it.copy(pendingCrop = uri to isAvatar) }

    fun onCropDismissed() =
        _uiState.update { it.copy(pendingCrop = null) }

    fun onCropped(savedPath: String, isAvatar: Boolean, onMessage: (String) -> Unit) {
        if (isAvatar) {
            updateAvatarImage(savedPath)
            onMessage("Foto profil diperbarui!")
        } else {
            updateBannerImage(savedPath)
            onMessage("Latar belakang diperbarui!")
        }
        _uiState.update { it.copy(pendingCrop = null) }
    }

    // --- profile music -----------------------------------------
    fun onMusicPickerShown() =
        _uiState.update { it.copy(showMusicPicker = true) }

    fun onMusicPickerDismissed() =
        _uiState.update { it.copy(showMusicPicker = false) }

    fun onMusicTrackSelected(track: ProfileMusicTrack) =
        _uiState.update {
            it.copy(showMusicPicker = false, trimmingTrack = track)
        }

    fun onTrimmerShown(track: ProfileMusicTrack) =
        _uiState.update { it.copy(trimmingTrack = track) }

    fun onTrimmerDismissed() =
        _uiState.update { it.copy(trimmingTrack = null) }

    fun onTrimmerConfirmed(track: ProfileMusicTrack, onMessage: (String) -> Unit) {
        setProfileMusic(track)
        _uiState.update { it.copy(trimmingTrack = null) }
        onMessage("Musik profil disimpan!")
    }

    fun onMusicRemoved(onMessage: (String) -> Unit) {
        setProfileMusic(null)
        onMessage("Musik profil dihapus.")
    }
}
