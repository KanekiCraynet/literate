package com.literate.novel.ui.viewmodel

import com.literate.novel.data.UserProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditProfilViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class Fake {
        val updates = mutableListOf<List<String>>()
        val messages = mutableListOf<String>()
        var usernameAvailable: Result<Boolean> = Result.success(true)
        var emailResult: Result<String> = Result.success("cek email")
        var unbindResult: Result<String> = Result.success("dilepas")
        var cooldown = 0
        var session = true
        var refreshed = 0
    }

    private fun viewModel(fake: Fake = Fake()) = EditProfilViewModel(
        profileChanges = MutableStateFlow(
            EditProfilData(
                profile = UserProfile(
                    "Nama Lama", "@lama", "lama@b.c", "bio lama",
                    0, 0, 0, emptyList()
                ),
                isGoogleLinked = true,
                linkedGoogleEmail = "g@b.c"
            )
        ),
        refreshAuthIdentities = { fake.refreshed++ },
        updateProfile = { name, username, email, bio ->
            fake.updates += listOf(name, username, email, bio)
        },
        updateAvatar = { _, _ -> },
        updateAvatarImage = {},
        updateBannerImage = {},
        updateBannerColor = {},
        setProfileMusic = {},
        usernameCooldownDays = { fake.cooldown },
        checkUsernameAvailable = { fake.usernameAvailable },
        requestEmailChange = { fake.emailResult },
        hasSession = { fake.session },
        unbindGoogle = { fake.unbindResult },
        isValidEmail = { it.contains("@") && it.contains(".") }
    )

    private fun EditProfilViewModel.enter() {
        onEntry()
        dispatcher.scheduler.runCurrent()
    }

    @Test
    fun `entry refreshes identities and field opens with current value`() {
        val fake = Fake()
        val vm = viewModel(fake)
        vm.enter()
        assertEquals(1, fake.refreshed)
        vm.onFieldOpened(EditProfileField.USERNAME)
        assertEquals("lama", vm.uiState.value.fieldValue)
        assertEquals(0, vm.uiState.value.usernameCooldownDays)
    }

    @Test
    fun `name submit validates and saves`() {
        val fake = Fake()
        val vm = viewModel(fake)
        vm.enter()
        vm.onFieldOpened(EditProfileField.NAME)
        vm.onFieldValueChange("   ")
        vm.onFieldSubmitted { fake.messages += it }
        assertEquals("Nama tidak boleh kosong.", vm.uiState.value.fieldError)
        assertTrue(fake.updates.isEmpty())
        vm.onFieldValueChange("Nama Baru")
        vm.onFieldSubmitted { fake.messages += it }
        assertEquals(
            listOf(listOf("Nama Baru", "@lama", "lama@b.c", "bio lama")),
            fake.updates
        )
        assertEquals(listOf("Nama diperbarui!"), fake.messages)
        assertNull(vm.uiState.value.editingField)
    }

    @Test
    fun `username check is debounced and submit saves when free`() {
        val fake = Fake()
        val vm = viewModel(fake)
        vm.enter()
        vm.onFieldOpened(EditProfileField.USERNAME)
        vm.onFieldValueChange("Baru Nama")
        // Spaces stripped and lowercased, as pre-ViewModel.
        assertEquals("barunama", vm.uiState.value.fieldValue)
        assertTrue(vm.uiState.value.isCheckingUsername)
        dispatcher.scheduler.advanceTimeBy(349)
        dispatcher.scheduler.runCurrent()
        assertNull(vm.uiState.value.isUsernameAvailable)
        dispatcher.scheduler.advanceTimeBy(1)
        dispatcher.scheduler.runCurrent()
        assertEquals(true, vm.uiState.value.isUsernameAvailable)
        assertFalse(vm.uiState.value.isCheckingUsername)
        vm.onFieldSubmitted { fake.messages += it }
        dispatcher.scheduler.runCurrent()
        assertEquals("@barunama", fake.updates.single()[1])
        assertNull(vm.uiState.value.editingField)
    }

    @Test
    fun `taken username and cooldown block the save`() {
        val fake = Fake()
        fake.usernameAvailable = Result.success(false)
        val vm = viewModel(fake)
        vm.enter()
        vm.onFieldOpened(EditProfileField.USERNAME)
        vm.onFieldValueChange("dipakai")
        dispatcher.scheduler.advanceTimeBy(350)
        dispatcher.scheduler.runCurrent()
        assertEquals(false, vm.uiState.value.isUsernameAvailable)
        vm.onFieldSubmitted { fake.messages += it }
        dispatcher.scheduler.runCurrent()
        assertTrue(fake.updates.isEmpty())
        assertEquals(
            "Username sudah dipakai, pilih username lain.",
            vm.uiState.value.fieldError
        )

        fake.cooldown = 3
        vm.onFieldOpened(EditProfileField.USERNAME)
        assertEquals(3, vm.uiState.value.usernameCooldownDays)
        vm.onFieldValueChange("lainnya")
        // Cooldown suppresses the availability check entirely.
        assertFalse(vm.uiState.value.isCheckingUsername)
        vm.onFieldSubmitted { fake.messages += it }
        assertTrue(
            vm.uiState.value.fieldError!!.contains("3 hari")
        )
    }

    @Test
    fun `email submit needs session and reports result`() {
        val fake = Fake()
        fake.session = false
        val vm = viewModel(fake)
        vm.enter()
        vm.onFieldOpened(EditProfileField.EMAIL)
        vm.onFieldValueChange("bukan-email")
        vm.onFieldSubmitted { fake.messages += it }
        assertEquals("Format email tidak valid.", vm.uiState.value.fieldError)
        vm.onFieldValueChange("baru@b.c")
        vm.onFieldSubmitted { fake.messages += it }
        assertTrue(vm.uiState.value.fieldError!!.contains("Masuk ke akun"))
        fake.session = true
        vm.onFieldSubmitted { fake.messages += it }
        dispatcher.scheduler.runCurrent()
        assertEquals(listOf("cek email"), fake.messages)
        assertNull(vm.uiState.value.editingField)
        assertFalse(vm.uiState.value.isSubmittingEmail)
    }

    @Test
    fun `google unbind closes dialog and reports outcome`() {
        val fake = Fake()
        val vm = viewModel(fake)
        vm.enter()
        vm.onGoogleRowClicked { fake.messages += it }
        assertTrue(vm.uiState.value.showUnbindGoogleDialog)
        vm.onUnbindConfirmed { fake.messages += it }
        dispatcher.scheduler.runCurrent()
        assertFalse(vm.uiState.value.showUnbindGoogleDialog)
        assertFalse(vm.uiState.value.isUnbindingGoogle)
        assertEquals(listOf("dilepas"), fake.messages)
    }

    @Test
    fun `leave resets transient dialog state`() {
        val vm = viewModel()
        vm.enter()
        vm.onFieldOpened(EditProfileField.BIO)
        vm.onMusicPickerShown()
        vm.onLeave()
        assertNull(vm.uiState.value.editingField)
        assertFalse(vm.uiState.value.showMusicPicker)
    }
}
