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
import com.literate.novel.ui.components.ImageCropDialog
import com.literate.novel.ui.dialogs.UsernameCheckTrailingIcon
import com.literate.novel.ui.components.NetworkImage
import com.literate.novel.ui.components.ProfileMusicPickerSheet
import com.literate.novel.ui.components.ProfileMusicTrimmerSheet
import com.literate.novel.ui.theme.*
import com.literate.novel.ui.viewmodel.EditProfilViewModel
import com.literate.novel.ui.viewmodel.EditProfileField
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.io.File

@Composable
fun EditProfilScreen(
    onBackClick: () -> Unit = {},
    onShowMessage: (String) -> Unit = {}
) {
    val viewModel: EditProfilViewModel = viewModel()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.onEntry() }
    DisposableEffect(Unit) {
        onDispose { viewModel.onLeave() }
    }
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val data = uiState.data
    val profile = data.profile
    val avatarImagePath = data.avatarImagePath
    val bannerImagePath = data.bannerImagePath
    val editingField = uiState.editingField
    val showUnbindGoogleDialog = uiState.showUnbindGoogleDialog
    val isUnbindingGoogle = uiState.isUnbindingGoogle
    val showPhotoOptionsDialog = uiState.showPhotoOptionsDialog
    val showBannerOptionsDialog = uiState.showBannerOptionsDialog
    val showMusicPicker = uiState.showMusicPicker
    val trimmingTrack = uiState.trimmingTrack
    val pendingCrop = uiState.pendingCrop
    val profileMusic = data.profileMusic

    val avatarPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.onCropRequested(uri, isAvatar = true)
        }
    }

    val bannerPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.onCropRequested(uri, isAvatar = false)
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

        item {
            Box(modifier = Modifier.fillMaxWidth()) {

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
                                .background(Color(data.bannerColor))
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
                                    .minimumInteractiveComponentSize()
                                    .size(36.dp)
                                    .semantics(mergeDescendants = true) {
                                        role = Role.Button
                                    }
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
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics(mergeDescendants = true) {
                                    role = Role.Button
                                }
                                .clickable {
                                    if (bannerImagePath.isNotBlank()) {
                                        viewModel.onBannerOptionsShown()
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
                                .heightIn(min = 48.dp)
                                .semantics(mergeDescendants = true) {
                                    role = Role.Button
                                }
                                .clickable { viewModel.onPhotoOptionsShown() }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }

                Surface(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 80.dp)
                        .size(96.dp)
                        .border(3.dp, BgDark, CircleShape)
                        .clickable { viewModel.onPhotoOptionsShown() },
                    shape = CircleShape,
                    color = Color(data.avatarColor)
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
                                text = data.avatarText,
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

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                com.literate.novel.ui.components.SectionHeader(title = "Profil Pengguna")
                EditProfileRow(
                    label = "Nama",
                    value = profile.name,
                    onClick = { viewModel.onFieldOpened(EditProfileField.NAME) }
                )
                EditProfileRow(
                    label = "Username",
                    value = "@$cleanUsername",
                    onClick = { viewModel.onFieldOpened(EditProfileField.USERNAME) },
                    trailingContent = {
                        Surface(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(32.dp)
                                .semantics(mergeDescendants = true) {
                                    role = Role.Button
                                    contentDescription = "Salin username"
                                }
                                .clickable {
                                    val handle = "@$cleanUsername"
                                    clipboardManager.setText(AnnotatedString(handle))
                                    onShowMessage("Username disalin!")
                                },
                            color = InputBg,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                CopyGlyph(modifier = Modifier.size(15.dp), color = Color.White)
                            }
                        }
                    }
                )
            }
            Spacer(modifier = Modifier.height(18.dp))
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                com.literate.novel.ui.components.SectionHeader(title = "Tentang & Akun")
                EditProfileRow(
                    label = "Bio",
                    value = profile.bio.ifBlank { "Tambahkan bio" },
                    isPlaceholder = profile.bio.isBlank(),
                    maxLines = 3,
                    onClick = { viewModel.onFieldOpened(EditProfileField.BIO) }
                )
                EditProfileRow(
                    label = "Email",
                    value = profile.email.ifBlank { "Tambahkan email" },
                    isPlaceholder = profile.email.isBlank(),
                    onClick = { viewModel.onFieldOpened(EditProfileField.EMAIL) }
                )
                EditProfileRow(
                    label = "Akun Google",
                    value = if (data.isGoogleLinked) {
                        data.linkedGoogleEmail.ifBlank { "Tertaut" }
                    } else {
                        "Tidak tertaut"
                    },
                    isPlaceholder = !data.isGoogleLinked,
                    onClick = { viewModel.onGoogleRowClicked(onShowMessage) }
                )
            }
            Spacer(modifier = Modifier.height(18.dp))
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                com.literate.novel.ui.components.SectionHeader(title = "Musik Profil")
                if (profileMusic != null) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = CardDark,
                        border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Picker action on the label only:
                            // trim/delete IconButtons stay
                            // separate accessible controls.
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .semantics(mergeDescendants = true) {
                                        role = Role.Button
                                        contentDescription =
                                            "Ganti musik profil"
                                    }
                                    .clickable {
                                        viewModel.onMusicPickerShown()
                                    }
                                    .wrapContentHeight(
                                        Alignment.CenterVertically
                                    )
                            ) {
                                Text(
                                    text = "Lagu Terpasang",
                                    color = TextSecondary,
                                    fontSize = 11.sp
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "♫  ${profileMusic.title} • ${profileMusic.artist}",
                                    color = TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(
                                onClick = { viewModel.onTrimmerShown(profileMusic) }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Edit,
                                    contentDescription = "Potong klip 30 detik",
                                    tint = Color.White,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                            IconButton(
                                onClick = { viewModel.onMusicRemoved(onShowMessage) }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Hapus musik",
                                    tint = TextSecondary,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                    }
                } else {
                    EditProfileRow(
                        label = "Musik",
                        value = "Tambahkan lagu",
                        isPlaceholder = true,
                        onClick = { viewModel.onMusicPickerShown() }
                    )
                }
            }
            Spacer(modifier = Modifier.height(32.dp))
        }
    }

    if (showMusicPicker) {
        ProfileMusicPickerSheet(
            savedTracks = data.savedMusicTracks,
            onDismiss = { viewModel.onMusicPickerDismissed() },
            onSelectTrack = { selected -> viewModel.onMusicTrackSelected(selected) },
            onShowMessage = onShowMessage
        )
    }

    trimmingTrack?.let { track ->
        ProfileMusicTrimmerSheet(
            track = track,
            onDismiss = { viewModel.onTrimmerDismissed() },
            onConfirm = { trimmed ->
                viewModel.onTrimmerConfirmed(trimmed, onShowMessage)
            },
            onShowMessage = onShowMessage
        )
    }

    pendingCrop?.let { (uri, isAvatar) ->
        ImageCropDialog(
            imageUri = uri,
            isAvatar = isAvatar,
            onDismiss = { viewModel.onCropDismissed() },
            onCropped = { savedPath ->
                viewModel.onCropped(savedPath, isAvatar, onShowMessage)
            },
            onError = onShowMessage
        )
    }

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
            onDismissRequest = { viewModel.onPhotoOptionsDismissed() },
            containerColor = CardDark,
            title = {
                Text("Ubah Foto Profil", color = TextPrimary, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = {
                            viewModel.onPhotoOptionsDismissed()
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
                            val isSelected = data.avatarColor == colorHex && avatarImagePath.isBlank()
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
                                    .minimumInteractiveComponentSize()
                                    .semantics(mergeDescendants = true) {
                                        role = Role.RadioButton
                                        selected = isSelected
                                        contentDescription =
                                            "Warna avatar #${colorHex.toString(16).uppercase()}"
                                    }
                                    .clickable {
                                        viewModel.onAvatarColorSelected(
                                            colorHex, onShowMessage
                                        )
                                    }
                            )
                        }
                    }

                    if (avatarImagePath.isNotBlank()) {
                        TextButton(
                            onClick = {
                                viewModel.onAvatarPhotoRemoved(onShowMessage)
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
                TextButton(onClick = { viewModel.onPhotoOptionsDismissed() }) {
                    Text("Tutup", color = TextSecondary)
                }
            }
        )
    }

    if (showBannerOptionsDialog) {
        val discordBannerColors = listOf(
            0xFF2B2D31L,
            0xFF18181BL,
            0xFF5865F2L,
            0xFF3B82F6L,
            0xFF00A8FCL,
            0xFF57F287L,
            0xFF23A55AL,
            0xFFFEE75CL,
            0xFFEB459EL,
            0xFFED4245L,
            0xFF9B59B6L,
            0xFF71717AL
        )
        AlertDialog(
            onDismissRequest = { viewModel.onBannerOptionsDismissed() },
            containerColor = CardDark,
            title = {
                Text("Latar Belakang Profil", color = TextPrimary, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = {
                            viewModel.onBannerOptionsDismissed()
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
                                    val isSelected = bannerImagePath.isBlank() && data.bannerColor == colorHex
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
                                            .minimumInteractiveComponentSize()
                                            .semantics(mergeDescendants = true) {
                                                role = Role.RadioButton
                                                selected = isSelected
                                                contentDescription =
                                                    "Warna banner #${colorHex.toString(16).uppercase()}"
                                            }
                                            .clickable {
                                                viewModel.onBannerColorSelected(
                                                    colorHex, onShowMessage
                                                )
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
                TextButton(onClick = { viewModel.onBannerOptionsDismissed() }) {
                    Text("Batal", color = TextSecondary)
                }
            }
        )
    }

    editingField?.let { field ->
        val title = when (field) {
            EditProfileField.NAME -> "Ubah Nama"
            EditProfileField.USERNAME -> "Ubah Nama Pengguna"
            EditProfileField.BIO -> "Ubah Bio"
            EditProfileField.EMAIL -> "Ubah Email"
        }
        val value = uiState.fieldValue
        val errorMsg = uiState.fieldError
        val isCheckingUsername = uiState.isCheckingUsername
        val isSubmittingEmail = uiState.isSubmittingEmail
        val isUsernameAvailable = uiState.isUsernameAvailable
        val cooldownDays = uiState.usernameCooldownDays

        AlertDialog(
            onDismissRequest = { viewModel.onFieldDismissed() },
            containerColor = CardDark,
            title = {
                Text(title, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = value,
                        onValueChange = { viewModel.onFieldValueChange(it) },
                        placeholder = when (field) {
                            EditProfileField.EMAIL -> {
                                { Text("contoh@email.com", color = TextMuted) }
                            }
                            EditProfileField.BIO -> {
                                { Text("Tulis bio singkat...", color = TextMuted) }
                            }
                            else -> null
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
                    if (field == EditProfileField.EMAIL) {
                        Text(
                            "Link konfirmasi akan dikirim ke email baru Anda.",
                            color = TextMuted,
                            fontSize = 11.sp
                        )
                    }
                    if (errorMsg != null) {
                        Text(errorMsg!!, color = Color(0xFFF87171), fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !isCheckingUsername && !isSubmittingEmail,
                    onClick = { viewModel.onFieldSubmitted(onShowMessage) },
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
                    onClick = { viewModel.onFieldDismissed() }
                ) {
                    Text("Batal", color = TextSecondary)
                }
            }
        )
    }

    if (showUnbindGoogleDialog) {
        AlertDialog(
            onDismissRequest = { viewModel.onUnbindDismissed() },
            containerColor = CardDark,
            title = {
                Text("Lepas Akun Google?", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            },
            text = {
                Text(
                    "Akun Google (${data.linkedGoogleEmail.ifBlank { "Tertaut" }}) akan dilepas dari akun LITERATE ini.",
                    color = TextSecondary,
                    fontSize = 12.sp
                )
            },
            confirmButton = {
                Button(
                    enabled = !isUnbindingGoogle,
                    onClick = { viewModel.onUnbindConfirmed(onShowMessage) },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF87171), contentColor = Color.White)
                ) {
                    Text(if (isUnbindingGoogle) "Melepas..." else "Lepas", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isUnbindingGoogle,
                    onClick = { viewModel.onUnbindDismissed() }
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
    onClick: () -> Unit,
    trailingContent: (@Composable () -> Unit)? = null
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = CardDark,
        border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Only the label/value column is the edit button:
            // trailing content (the username copy button) stays
            // a separate accessible control.
            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .semantics(mergeDescendants = true) { role = Role.Button }
                    .clickable(onClick = onClick)
                    .wrapContentHeight(Alignment.CenterVertically)
            ) {
                Text(
                    text = label,
                    color = TextSecondary,
                    fontSize = 11.sp
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = value,
                    color = if (isPlaceholder) TextMuted else TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = if (isPlaceholder) FontWeight.Normal else FontWeight.SemiBold,
                    maxLines = maxLines,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (trailingContent != null) {
                Spacer(modifier = Modifier.width(8.dp))
                trailingContent()
            }
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = Icons.Default.Edit,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(16.dp)
            )
        }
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

        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.06f, bodyTop),
            size = Size(w * 0.88f, bodyHeight),
            cornerRadius = CornerRadius(radius, radius)
        )

        val bumpPath = Path().apply {
            moveTo(w * 0.32f, bodyTop)
            lineTo(w * 0.39f, h * 0.12f)
            lineTo(w * 0.61f, h * 0.12f)
            lineTo(w * 0.68f, bodyTop)
            close()
        }
        drawPath(path = bumpPath, color = color)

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
