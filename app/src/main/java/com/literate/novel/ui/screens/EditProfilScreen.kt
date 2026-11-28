package com.literate.novel.ui.screens

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.literate.novel.data.NovelRepository
import com.literate.novel.data.ProfileMusicTrack
import com.literate.novel.data.SupabaseSync
import com.literate.novel.ui.components.ImageCropDialog
import com.literate.novel.ui.dialogs.UsernameCheckTrailingIcon
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.literate.novel.ui.components.NetworkImage
import com.literate.novel.ui.components.ProfileMusicPickerSheet
import com.literate.novel.ui.components.ProfileMusicTrimmerSheet
import com.literate.novel.ui.theme.*
import java.io.File

private enum class EditProfileField {
    NAME,
    USERNAME,
    BIO,
    EMAIL
}

@Composable
fun EditProfilScreen(
    onBackClick: () -> Unit = {},
    onShowMessage: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val profile = NovelRepository.userProfile
    val avatarImagePath = NovelRepository.avatarImagePath
    val bannerImagePath = NovelRepository.bannerImagePath

    var editingField by remember { mutableStateOf<EditProfileField?>(null) }
    var pendingEmailVerification by remember { mutableStateOf<String?>(null) }
    var showPhotoOptionsDialog by remember { mutableStateOf(false) }
    var showBannerOptionsDialog by remember { mutableStateOf(false) }
    var showMusicPicker by remember { mutableStateOf(false) }
    var trimmingTrack by remember { mutableStateOf<ProfileMusicTrack?>(null) }
    var pendingCrop by remember { mutableStateOf<Pair<Uri, Boolean>?>(null) } // Uri to isAvatar
    val profileMusic = NovelRepository.profileMusic

    val avatarPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pendingCrop = uri to true
        }
    }

    val bannerPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pendingCrop = uri to false
        }
    }

    val avatarBitmap = produceState<androidx.compose.ui.graphics.ImageBitmap?>(initialValue = null, avatarImagePath) {
        value = if (avatarImagePath.isNotBlank()) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.literate.novel.ui.components.decodeLocalImageDownsampled(avatarImagePath, 256)
            }
        } else null
    }.value
    val bannerBitmap = produceState<androidx.compose.ui.graphics.ImageBitmap?>(initialValue = null, bannerImagePath) {
        value = if (bannerImagePath.isNotBlank()) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.literate.novel.ui.components.decodeLocalImageDownsampled(bannerImagePath, 720)
            }
        } else null
    }.value

    val cleanUsername = profile.username.removePrefix("@")

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
    ) {
        // 1. Top Banner + Overlapping Centered Avatar + "Ubah foto"
        item {
            Box(modifier = Modifier.fillMaxWidth()) {
                // Banner
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(156.dp)
                ) {
                    if (bannerBitmap != null) {
                        Image(
                            bitmap = bannerBitmap,
                            contentDescription = "Latar belakang profil",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color(NovelRepository.bannerColor))
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        Color(0x2E000000)
                                    )
                                )
                            )
                    )

                    // Top bar controls over banner
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Surface(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clickable(onClick = onBackClick),
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0x88000000)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                        contentDescription = "Kembali",
                                        tint = Color.White,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                            Text(
                                text = "Edit Profil",
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        Surface(
                            modifier = Modifier.clickable {
                                if (bannerImagePath.isNotBlank()) {
                                    showBannerOptionsDialog = true
                                } else {
                                    bannerPickerLauncher.launch(arrayOf("image/*"))
                                }
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0x88000000)
                        ) {
                            Text(
                                text = "Ganti Latar",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                            )
                        }
                    }
                }

                // Rounded top dark sheet + overlapping avatar
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 128.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                            .background(BgDark)
                            .padding(top = 56.dp),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        Text(
                            text = "Ubah foto",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clickable { showPhotoOptionsDialog = true }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }

                // Centered overlapping Avatar with camera icon
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 80.dp)
                        .size(96.dp)
                        .border(3.dp, BgDark, CircleShape)
                        .clickable { showPhotoOptionsDialog = true },
                    shape = CircleShape,
                    color = Color(NovelRepository.avatarColor)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (avatarBitmap != null) {
                            Image(
                                bitmap = avatarBitmap,
                                contentDescription = "Foto profil",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        } else {
                            Text(
                                text = NovelRepository.avatarText,
                                color = Color.White,
                                fontSize = 28.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color(0x28000000)),
                            contentAlignment = Alignment.Center
                        ) {
                            CameraGlyph(modifier = Modifier.size(30.dp), color = Color.White)
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // 2. Identity Card (Nama, Username, Salin Username)
        item {
            Text(
                text = "Identitas",
                color = TextSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
            )
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                shape = RoundedCornerShape(14.dp),
                color = CardDark
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    EditProfileRow(
                        label = "Nama",
                        value = profile.name,
                        onClick = { editingField = EditProfileField.NAME }
                    )
                    EditProfileRow(
                        label = "Username",
                        value = "@$cleanUsername",
                        onClick = { editingField = EditProfileField.USERNAME }
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                val handle = "@$cleanUsername"
                                clipboardManager.setText(AnnotatedString(handle))
                                onShowMessage("Username disalin!")
                            }
                            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Spacer(modifier = Modifier.width(116.dp))
                        Text(
                            text = "Salin username",
                            color = TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        CopyGlyph(modifier = Modifier.size(16.dp), color = Color.White)
                    }
                }
            }
            Spacer(modifier = Modifier.height(18.dp))
        }

        // 3. Section: Info dasar (Bio & Email)
        item {
            Text(
                text = "Info dasar",
                color = TextSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
            )
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                shape = RoundedCornerShape(14.dp),
                color = CardDark
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    EditProfileRow(
                        label = "Bio",
                        value = profile.bio.ifBlank { "Tambahkan bio" },
                        isPlaceholder = profile.bio.isBlank(),
                        maxLines = 3,
                        onClick = { editingField = EditProfileField.BIO }
                    )
                    EditProfileRow(
                        label = "Email",
                        value = profile.email.ifBlank { "Tambahkan email" },
                        isPlaceholder = profile.email.isBlank(),
                        onClick = { editingField = EditProfileField.EMAIL }
                    )
                }
            }
            Spacer(modifier = Modifier.height(18.dp))
        }

        // 4. Section: Musik Profil (IG style 30s YT Music)
        item {
            Text(
                text = "Musik di profil Anda",
                color = TextSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
            )
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                shape = RoundedCornerShape(14.dp),
                color = CardDark
            ) {
                if (profileMusic != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showMusicPicker = true }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "♫  ${profileMusic.title} • ${profileMusic.artist}",
                            color = TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { trimmingTrack = profileMusic },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = "Potong klip 30 detik",
                                tint = TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        IconButton(
                            onClick = {
                                NovelRepository.setProfileMusicTrack(null)
                                onShowMessage("Musik profil dihapus.")
                            },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Hapus musik",
                                tint = TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                } else {
                    EditProfileRow(
                        label = "Musik",
                        value = "Tambahkan lagu",
                        isPlaceholder = true,
                        onClick = { showMusicPicker = true }
                    )
                }
            }
            Spacer(modifier = Modifier.height(32.dp))
        }
    }

    if (showMusicPicker) {
        ProfileMusicPickerSheet(
            onDismiss = { showMusicPicker = false },
            onSelectTrack = { selected ->
                showMusicPicker = false
                trimmingTrack = selected
            },
            onShowMessage = onShowMessage
        )
    }

    trimmingTrack?.let { track ->
        ProfileMusicTrimmerSheet(
            track = track,
            onDismiss = { trimmingTrack = null },
            onConfirm = { trimmed ->
                NovelRepository.setProfileMusicTrack(trimmed)
                trimmingTrack = null
                onShowMessage("Musik profil disimpan!")
            },
            onShowMessage = onShowMessage
        )
    }

    pendingCrop?.let { (uri, isAvatar) ->
        ImageCropDialog(
            imageUri = uri,
            isAvatar = isAvatar,
            onDismiss = { pendingCrop = null },
            onCropped = { savedPath ->
                if (isAvatar) {
                    NovelRepository.updateProfileAvatarImage(savedPath)
                    onShowMessage("Foto profil diperbarui!")
                } else {
                    NovelRepository.updateProfileBannerImage(savedPath)
                    onShowMessage("Latar belakang diperbarui!")
                }
                pendingCrop = null
            },
            onError = onShowMessage
        )
    }

    // Photo options dialog (Galeri / Warna Avatar / Hapus Foto)
    if (showPhotoOptionsDialog) {
        val avatarPalette = listOf(
            0xFF1F1E2E,
            0xFF0D9488,
            0xFF2563EB,
            0xFF7C3AED,
            0xFFDB2777,
            0xFFD97706
        )
        AlertDialog(
            onDismissRequest = { showPhotoOptionsDialog = false },
            containerColor = CardDark,
            title = {
                Text("Ubah Foto Profil", color = TextPrimary, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = {
                            showPhotoOptionsDialog = false
                            avatarPickerLauncher.launch(arrayOf("image/*"))
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.White,
                            contentColor = Color.Black
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Pilih Foto dari Galeri", fontWeight = FontWeight.Bold)
                    }

                    Text(
                        text = "Atau pilih warna inisial avatar:",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        avatarPalette.forEach { colorHex ->
                            val isSelected = NovelRepository.avatarColor == colorHex && avatarImagePath.isBlank()
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(Color(colorHex))
                                    .border(
                                        width = if (isSelected) 2.5.dp else 1.dp,
                                        color = if (isSelected) Color.White else DividerDark,
                                        shape = CircleShape
                                    )
                                    .clickable {
                                        NovelRepository.updateProfileAvatarImage("")
                                        val initialChar = profile.name.trim().take(1).uppercase().ifBlank { "G" }
                                        NovelRepository.updateAvatar(initialChar, colorHex)
                                        showPhotoOptionsDialog = false
                                        onShowMessage("Warna avatar diperbarui!")
                                    }
                            )
                        }
                    }

                    if (avatarImagePath.isNotBlank()) {
                        TextButton(
                            onClick = {
                                NovelRepository.updateProfileAvatarImage("")
                                showPhotoOptionsDialog = false
                                onShowMessage("Foto profil dihapus.")
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Hapus Foto Saat Ini", color = Color(0xFFF87171))
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showPhotoOptionsDialog = false }) {
                    Text("Tutup", color = TextSecondary)
                }
            }
        )
    }

    if (showBannerOptionsDialog) {
        val discordBannerColors = listOf(
            0xFF2B2D31L, // Discord Charcoal
            0xFF18181BL, // Obsidian
            0xFF5865F2L, // Discord Blurple
            0xFF3B82F6L, // Blue
            0xFF00A8FCL, // Sky
            0xFF57F287L, // Mint Green
            0xFF23A55AL, // Emerald
            0xFFFEE75CL, // Yellow
            0xFFEB459EL, // Fuchsia
            0xFFED4245L, // Crimson
            0xFF9B59B6L, // Purple
            0xFF71717AL  // Muted Gray
        )
        AlertDialog(
            onDismissRequest = { showBannerOptionsDialog = false },
            containerColor = CardDark,
            title = {
                Text("Latar Belakang Profil", color = TextPrimary, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = {
                            showBannerOptionsDialog = false
                            bannerPickerLauncher.launch(arrayOf("image/*"))
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.White,
                            contentColor = Color.Black
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Pilih Gambar dari Galeri", fontWeight = FontWeight.Bold)
                    }

                    Text(
                        text = "Atau Pilih Warna Banner",
                        color = TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        discordBannerColors.chunked(6).forEach { rowColors ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                rowColors.forEach { colorHex ->
                                    val isSelected = bannerImagePath.isBlank() && NovelRepository.bannerColor == colorHex
                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .clip(CircleShape)
                                            .background(Color(colorHex))
                                            .border(
                                                width = if (isSelected) 2.5.dp else 1.dp,
                                                color = if (isSelected) Color.White else DividerDark,
                                                shape = CircleShape
                                            )
                                            .clickable {
                                                NovelRepository.updateProfileBannerColor(colorHex)
                                                showBannerOptionsDialog = false
                                                onShowMessage("Warna banner diperbarui.")
                                            }
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showBannerOptionsDialog = false }) {
                    Text("Batal", color = TextSecondary)
                }
            }
        )
    }

    // Inline field editor dialog
    editingField?.let { field ->
        val title = when (field) {
            EditProfileField.NAME -> "Ubah Nama"
            EditProfileField.USERNAME -> "Ubah Nama Pengguna"
            EditProfileField.BIO -> "Ubah Bio"
            EditProfileField.EMAIL -> "Ubah Email"
        }
        val initialValue = when (field) {
            EditProfileField.NAME -> profile.name
            EditProfileField.USERNAME -> cleanUsername
            EditProfileField.BIO -> profile.bio
            EditProfileField.EMAIL -> profile.email
        }
        var value by remember(field) { mutableStateOf(initialValue) }
        var errorMsg by remember(field) { mutableStateOf<String?>(null) }
        var isCheckingUsername by remember(field) { mutableStateOf(false) }
        var isSubmittingEmail by remember(field) { mutableStateOf(false) }
        var isUsernameAvailable by remember(field) { mutableStateOf<Boolean?>(null) }
        val fieldScope = rememberCoroutineScope()
        val cooldownDays = if (field == EditProfileField.USERNAME) NovelRepository.getRemainingUsernameCooldownDays() else 0

        LaunchedEffect(value, field) {
            if (field != EditProfileField.USERNAME) return@LaunchedEffect
            val clean = value.trim().removePrefix("@").lowercase()
            if (clean.length < 3 || clean.equals(cleanUsername, ignoreCase = true) || cooldownDays > 0) {
                isCheckingUsername = false
                isUsernameAvailable = null
                return@LaunchedEffect
            }
            isCheckingUsername = true
            isUsernameAvailable = null
            delay(350)
            val res = SupabaseSync.checkUsernameAvailable(clean, excludeSelf = true)
            isCheckingUsername = false
            isUsernameAvailable = res.getOrNull()
        }

        AlertDialog(
            onDismissRequest = { editingField = null },
            containerColor = CardDark,
            title = {
                Text(title, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = value,
                        onValueChange = {
                            value = if (field == EditProfileField.USERNAME) it.replace(" ", "").lowercase() else it
                            errorMsg = null
                        },
                        prefix = if (field == EditProfileField.USERNAME) {
                            { Text("@", color = TextSecondary) }
                        } else null,
                        trailingIcon = if (field == EditProfileField.USERNAME) {
                            {
                                UsernameCheckTrailingIcon(
                                    isChecking = isCheckingUsername,
                                    isAvailable = isUsernameAvailable
                                )
                            }
                        } else null,
                        singleLine = field != EditProfileField.BIO,
                        minLines = if (field == EditProfileField.BIO) 3 else 1,
                        maxLines = if (field == EditProfileField.BIO) 5 else 1,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Color.White,
                            unfocusedBorderColor = DividerDark,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary,
                            cursorColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (field == EditProfileField.USERNAME) {
                        val hintText = if (cooldownDays > 0) {
                            "Cooldown aktif: username baru bisa diganti lagi dalam $cooldownDays hari."
                        } else {
                            "Username hanya dapat diganti setiap 7 hari sekali."
                        }
                        Text(hintText, color = TextMuted, fontSize = 11.sp)
                    }
                    if (errorMsg != null) {
                        Text(errorMsg!!, color = Color(0xFFF87171), fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !isCheckingUsername && !isSubmittingEmail,
                    onClick = {
                        val trimmed = value.trim()
                        when (field) {
                            EditProfileField.NAME -> {
                                if (trimmed.isBlank()) {
                                    errorMsg = "Nama tidak boleh kosong."
                                    return@Button
                                }
                                NovelRepository.updateUserProfile(trimmed, profile.username, profile.email, profile.bio)
                                val initialChar = trimmed.take(1).uppercase().ifBlank { "G" }
                                NovelRepository.updateAvatar(initialChar, NovelRepository.avatarColor)
                                onShowMessage("Nama diperbarui!")
                                editingField = null
                            }
                            EditProfileField.USERNAME -> {
                                val clean = trimmed.removePrefix("@").lowercase()
                                if (clean.length < 3) {
                                    errorMsg = "Username minimal 3 karakter."
                                    return@Button
                                }
                                if (clean.equals(cleanUsername, ignoreCase = true)) {
                                    editingField = null
                                    return@Button
                                }
                                if (cooldownDays > 0) {
                                    errorMsg = "Username baru bisa diganti lagi dalam $cooldownDays hari."
                                    return@Button
                                }
                                isCheckingUsername = true
                                fieldScope.launch {
                                    val availableResult = SupabaseSync.checkUsernameAvailable(clean, excludeSelf = true)
                                    isCheckingUsername = false
                                    val isAvailable = availableResult.getOrNull() == true
                                    if (!isAvailable) {
                                        errorMsg = availableResult.exceptionOrNull()?.message
                                            ?: "Username sudah dipakai, pilih username lain."
                                    } else {
                                        NovelRepository.updateUserProfile(profile.name, "@$clean", profile.email, profile.bio)
                                        onShowMessage("Nama pengguna diperbarui!")
                                        editingField = null
                                    }
                                }
                            }
                            EditProfileField.BIO -> {
                                NovelRepository.updateUserProfile(profile.name, profile.username, profile.email, trimmed)
                                onShowMessage("Bio diperbarui!")
                                editingField = null
                            }
                            EditProfileField.EMAIL -> {
                                val cleanNewEmail = trimmed.lowercase()
                                if (!android.util.Patterns.EMAIL_ADDRESS.matcher(cleanNewEmail).matches()) {
                                    errorMsg = "Format email tidak valid."
                                    return@Button
                                }
                                if (cleanNewEmail.equals(profile.email.trim(), ignoreCase = true)) {
                                    editingField = null
                                    return@Button
                                }
                                if (!SupabaseSync.hasSession) {
                                    errorMsg = "Masuk ke akun terlebih dahulu untuk mengganti email."
                                    return@Button
                                }
                                isSubmittingEmail = true
                                errorMsg = null
                                fieldScope.launch {
                                    val reqRes = SupabaseSync.requestEmailChange(cleanNewEmail)
                                    isSubmittingEmail = false
                                    reqRes.onSuccess { msg ->
                                        editingField = null
                                        pendingEmailVerification = cleanNewEmail
                                        onShowMessage(msg)
                                    }.onFailure { err ->
                                        errorMsg = err.message ?: "Gagal mengirim verifikasi ke email baru."
                                    }
                                }
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color.Black
                    )
                ) {
                    Text(
                        when {
                            isCheckingUsername -> "Mengecek..."
                            isSubmittingEmail -> "Mengirim..."
                            field == EditProfileField.EMAIL -> "Kirim Verifikasi"
                            else -> "Simpan"
                        },
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isSubmittingEmail,
                    onClick = { editingField = null }
                ) {
                    Text("Batal", color = TextSecondary)
                }
            }
        )
    }

    pendingEmailVerification?.let { targetEmail ->
        var otpCode by remember(targetEmail) { mutableStateOf("") }
        var otpError by remember(targetEmail) { mutableStateOf<String?>(null) }
        var isVerifyingOtp by remember(targetEmail) { mutableStateOf(false) }
        var isResendingOtp by remember(targetEmail) { mutableStateOf(false) }
        val otpScope = rememberCoroutineScope()

        AlertDialog(
            onDismissRequest = { if (!isVerifyingOtp) pendingEmailVerification = null },
            containerColor = CardDark,
            title = {
                Text("Verifikasi Email Baru", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Masukkan kode verifikasi 6 digit yang dikirim ke $targetEmail. Email di akun dan login akan diganti setelah verifikasi berhasil.",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                    OutlinedTextField(
                        value = otpCode,
                        onValueChange = { raw ->
                            otpCode = raw.filter { it.isDigit() }.take(6)
                            otpError = null
                        },
                        label = { Text("Kode OTP (6 digit)", color = TextSecondary) },
                        singleLine = true,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Number
                        ),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Color.White,
                            unfocusedBorderColor = DividerDark,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary,
                            cursorColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (otpError != null) {
                        Text(otpError!!, color = Color(0xFFF87171), fontSize = 12.sp)
                    }
                    TextButton(
                        enabled = !isVerifyingOtp && !isResendingOtp,
                        onClick = {
                            isResendingOtp = true
                            otpError = null
                            otpScope.launch {
                                val res = SupabaseSync.requestEmailChange(targetEmail)
                                isResendingOtp = false
                                res.onSuccess { msg -> onShowMessage(msg) }
                                    .onFailure { err -> otpError = err.message ?: "Gagal mengirim ulang kode." }
                            }
                        },
                        contentPadding = PaddingValues(0.dp)
                    ) {
                        Text(
                            if (isResendingOtp) "Mengirim ulang..." else "Kirim ulang kode verifikasi",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !isVerifyingOtp && otpCode.length == 6,
                    onClick = {
                        isVerifyingOtp = true
                        otpError = null
                        otpScope.launch {
                            val res = SupabaseSync.verifyEmailChangeOtp(targetEmail, otpCode)
                            isVerifyingOtp = false
                            res.onSuccess { verifiedEmail ->
                                pendingEmailVerification = null
                                onShowMessage("Email berhasil diverifikasi dan diubah ke $verifiedEmail!")
                            }.onFailure { err ->
                                otpError = err.message ?: "Verifikasi gagal."
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color.Black
                    )
                ) {
                    Text(if (isVerifyingOtp) "Memverifikasi..." else "Verifikasi", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isVerifyingOtp,
                    onClick = { pendingEmailVerification = null }
                ) {
                    Text("Batal", color = TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun EditProfileRow(
    label: String,
    value: String,
    isPlaceholder: Boolean = false,
    maxLines: Int = 1,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = TextSecondary,
            fontSize = 14.sp,
            modifier = Modifier.width(116.dp)
        )
        Text(
            text = value,
            color = if (isPlaceholder) TextMuted else TextPrimary,
            fontSize = 14.sp,
            fontWeight = if (isPlaceholder) FontWeight.Normal else FontWeight.SemiBold,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = TextSecondary,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun CameraGlyph(modifier: Modifier = Modifier, color: Color = Color.White) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val bodyTop = h * 0.25f
        val bodyHeight = h * 0.62f
        val radius = w * 0.14f

        // Camera body
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.06f, bodyTop),
            size = Size(w * 0.88f, bodyHeight),
            cornerRadius = CornerRadius(radius, radius)
        )
        // Top viewfinder bump
        val bumpPath = Path().apply {
            moveTo(w * 0.32f, bodyTop)
            lineTo(w * 0.39f, h * 0.12f)
            lineTo(w * 0.61f, h * 0.12f)
            lineTo(w * 0.68f, bodyTop)
            close()
        }
        drawPath(path = bumpPath, color = color)

        // Lens cutout ring
        drawCircle(
            color = Color(0xCC0D1821),
            radius = w * 0.19f,
            center = Offset(w * 0.5f, bodyTop + bodyHeight * 0.52f)
        )
        drawCircle(
            color = color,
            radius = w * 0.11f,
            center = Offset(w * 0.5f, bodyTop + bodyHeight * 0.52f)
        )
    }
}

@Composable
private fun CopyGlyph(modifier: Modifier = Modifier, color: Color = TextSecondary) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = w * 0.11f
        val radius = w * 0.14f

        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.28f, h * 0.08f),
            size = Size(w * 0.62f, h * 0.68f),
            cornerRadius = CornerRadius(radius, radius),
            style = Stroke(width = stroke)
        )
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.10f, h * 0.26f),
            size = Size(w * 0.62f, h * 0.68f),
            cornerRadius = CornerRadius(radius, radius),
            style = Stroke(width = stroke)
        )
    }
}
