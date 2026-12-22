package com.literate.novel.ui.screens

import android.graphics.Typeface
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.literate.novel.data.AppUpdater
import com.literate.novel.data.GuestStorage
import com.literate.novel.data.LiterateCache
import com.literate.novel.data.NovelRepository
import com.literate.novel.ui.components.AppUpdateCard
import com.literate.novel.ui.components.LiterateIcons
import com.literate.novel.ui.components.SectionHeader
import com.literate.novel.ui.components.VoxNexusModelCard
import com.literate.novel.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun InformasiAkunScreen(
    onBackClick: () -> Unit = {},
    onShowMessage: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val appSettings = NovelRepository.appSettings
    var readerPrefs by remember { mutableStateOf(GuestStorage.loadReaderPrefs()) }

    var isSaved by remember { mutableStateOf(false) }

    var showFontDialog by remember { mutableStateOf(false) }
    var showTextSizeDialog by remember { mutableStateOf(false) }
    var cacheSizeText by remember { mutableStateOf("Menghitung...") }

    LaunchedEffect(Unit) {
        AppUpdater.checkForUpdate(context)
        cacheSizeText = withContext(Dispatchers.IO) {
            LiterateCache.getFormattedCacheSize()
        }
    }

    val fontPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        try {
            var fileName = "custom_font.ttf"
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (cursor.moveToFirst() && nameIdx >= 0) {
                    fileName = cursor.getString(nameIdx) ?: fileName
                }
            }
            val lower = fileName.lowercase()
            if (!lower.endsWith(".ttf") && !lower.endsWith(".otf")) {
                onShowMessage("Pilih file font berformat .ttf atau .otf")
                return@rememberLauncherForActivityResult
            }
            val fontsDir = File(context.filesDir, "custom_fonts").apply { mkdirs() }
            val destFile = File(fontsDir, fileName)
            context.contentResolver.openInputStream(uri)?.use { input ->
                destFile.outputStream().use { output -> input.copyTo(output) }
            }
            Typeface.createFromFile(destFile)
            NovelRepository.updateAppSettings(
                appSettings.copy(
                    customFontName = fileName,
                    customFontPath = destFile.absolutePath,
                    readerFontStyle = "CUSTOM"
                )
            )
            onShowMessage("Font \"$fileName\" berhasil dipasang!")
        } catch (_: Exception) {
            onShowMessage("Gagal memuat file font. Pastikan file .ttf/.otf valid.")
        }
    }

    val fontLabel = when (appSettings.readerFontStyle) {
        "CUSTOM" -> appSettings.customFontName.ifBlank { "Kustom" }
        "SERIF" -> "Serif"
        "MONO" -> "Monospace"
        else -> "Sans-Serif"
    }
    val spacingLabel = when (readerPrefs.lineHeightMultiplier) {
        1.4f -> "Rapat"
        2.0f -> "Lega"
        else -> "Normal"
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            .padding(horizontal = 16.dp)
    ) {

        item {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "‹ Kembali",
                color = MintSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clickable(onClick = onBackClick)
                    .padding(vertical = 4.dp)
            )
            Spacer(modifier = Modifier.height(6.dp))
        }

        item {
            Text(
                text = "Pengaturan",
                color = TextPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Atur preferensi aplikasi dan pengalaman membaca.",
                color = TextSecondary,
                fontSize = 13.sp
            )
            Spacer(modifier = Modifier.height(16.dp))
        }

        item {
            SectionHeader(title = "Tampilan & Pembaca")
            Spacer(modifier = Modifier.height(10.dp))

            SettingActionCard(
                title = "Font Pembaca",
                subtitle = fontLabel,
                onClick = { showFontDialog = true }
            )
            Spacer(modifier = Modifier.height(6.dp))
            SettingActionCard(
                title = "Ukuran & Spasi Teks",
                subtitle = "${readerPrefs.fontSizeSp}sp · $spacingLabel",
                onClick = { showTextSizeDialog = true }
            )
            Spacer(modifier = Modifier.height(6.dp))
            SettingToggleCard(
                title = "Mode Layar Penuh",
                subtitle = "Sembunyikan bilah sistem secara otomatis saat membaca.",
                checked = appSettings.fullscreenReader,
                onCheckedChange = { enabled ->
                    NovelRepository.updateAppSettings(appSettings.copy(fullscreenReader = enabled))
                    isSaved = false
                }
            )
            Spacer(modifier = Modifier.height(6.dp))
            SettingToggleCard(
                title = "Tetap Nyalakan Layar",
                subtitle = "Cegah layar mati otomatis ketika sedang membaca novel.",
                checked = appSettings.keepScreenOn,
                onCheckedChange = { enabled ->
                    NovelRepository.updateAppSettings(appSettings.copy(keepScreenOn = enabled))
                    isSaved = false
                }
            )
            Spacer(modifier = Modifier.height(18.dp))
        }

        item {
            SectionHeader(title = "Terjemahan & Penyimpanan")
            Spacer(modifier = Modifier.height(10.dp))

            SettingToggleCard(
                title = "Terjemahan Otomatis",
                subtitle = "Terjemahkan bab berbahasa asing ke Bahasa Indonesia secara otomatis.",
                checked = appSettings.autoTranslateId,
                onCheckedChange = { enabled ->
                    NovelRepository.updateAppSettings(appSettings.copy(autoTranslateId = enabled))
                    isSaved = false
                }
            )
            Spacer(modifier = Modifier.height(6.dp))
            VoxNexusModelCard(onShowMessage = onShowMessage)
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Powered by VoxNexus. Modul terjemahan di perangkat memakai model VoxNexus-MT-0.6B yang tunduk pada VoxNexus MT Community License 1.0 dan Gemma Terms of Use; teks lengkap ada di Bantuan, Tentang Literate, Lisensi VoxNexus & Gemma.",
                color = TextMuted,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
            Spacer(modifier = Modifier.height(6.dp))
            SettingToggleCard(
                title = "Pra-muat Bab Berikutnya",
                subtitle = "Siapkan bab selanjutnya di latar belakang agar bebas jeda.",
                checked = appSettings.autoPreloadNext,
                onCheckedChange = { enabled ->
                    NovelRepository.updateAppSettings(appSettings.copy(autoPreloadNext = enabled))
                    isSaved = false
                }
            )
            Spacer(modifier = Modifier.height(6.dp))
            SettingToggleCard(
                title = "Scroll Otomatis ke Bab Berikutnya",
                subtitle = "Lanjutkan membaca bab selanjutnya secara mulus saat menggulir ke bawah.",
                checked = appSettings.autoNextChapterScroll,
                onCheckedChange = { enabled ->
                    NovelRepository.updateAppSettings(appSettings.copy(autoNextChapterScroll = enabled))
                    isSaved = false
                }
            )
            Spacer(modifier = Modifier.height(6.dp))
            if (AppUpdater.availableUpdate != null) {
                AppUpdateCard()
                Spacer(modifier = Modifier.height(6.dp))
            }
            SettingActionCard(
                title = "Bersihkan Cache Offline",
                subtitle = "Ukuran saat ini: $cacheSizeText",
                onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { LiterateCache.clearAll() }
                        cacheSizeText = "0 B"
                        onShowMessage("Cache berhasil dibersihkan!")
                    }
                }
            )
            Spacer(modifier = Modifier.height(20.dp))

            Button(
                onClick = {
                    NovelRepository.updateAppSettings(appSettings)
                    GuestStorage.saveReaderPrefs(readerPrefs)
                    isSaved = true
                    onShowMessage("Pengaturan berhasil disimpan!")
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MintPrimary,
                    contentColor = Color.Black
                ),
                shape = RoundedCornerShape(23.dp)
            ) {
                Text(
                    text = if (isSaved) "Tersimpan ✓" else "Simpan Pengaturan",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
            }
            Spacer(modifier = Modifier.height(30.dp))
        }
    }

    if (showFontDialog) {
        val fonts = buildList {
            add("SANS" to "Sans-Serif")
            add("SERIF" to "Serif")
            add("MONO" to "Monospace")
            if (appSettings.customFontName.isNotBlank()) {
                add("CUSTOM" to "Kustom (${appSettings.customFontName})")
            }
        }
        AlertDialog(
            onDismissRequest = { showFontDialog = false },
            containerColor = CardDark,
            title = { Text("Pilih Font Pembaca", color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    fonts.forEach { (key, label) ->
                        val selected = appSettings.readerFontStyle == key
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    NovelRepository.updateAppSettings(appSettings.copy(readerFontStyle = key))
                                    val updated = readerPrefs.copy(useSerifFont = key == "SERIF")
                                    readerPrefs = updated
                                    GuestStorage.saveReaderPrefs(updated)
                                    showFontDialog = false
                                },
                            color = if (selected) MintPrimary else InputBg,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = label,
                                color = if (selected) Color.Black else TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Button(
                        onClick = { fontPickerLauncher.launch(arrayOf("*/*")) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = ButtonDarkBg, contentColor = MintSecondary),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("Upload Font", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showFontDialog = false }) { Text("Tutup", color = CyanAccent) }
            }
        )
    }

    if (showTextSizeDialog) {
        AlertDialog(
            onDismissRequest = { showTextSizeDialog = false },
            containerColor = CardDark,
            title = { Text("Ukuran & Spasi Teks", color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Ukuran Huruf", color = TextSecondary, fontSize = 12.sp)
                        Text("${readerPrefs.fontSizeSp}sp", color = CyanAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Surface(
                            modifier = Modifier.weight(1f).clickable {
                                if (readerPrefs.fontSizeSp > 13) {
                                    val updated = readerPrefs.copy(fontSizeSp = readerPrefs.fontSizeSp - 1)
                                    readerPrefs = updated
                                    GuestStorage.saveReaderPrefs(updated)
                                }
                            },
                            color = InputBg,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Box(modifier = Modifier.padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                                Text("A -", color = TextPrimary, fontWeight = FontWeight.Bold)
                            }
                        }
                        Surface(
                            modifier = Modifier.weight(1f).clickable {
                                if (readerPrefs.fontSizeSp < 24) {
                                    val updated = readerPrefs.copy(fontSizeSp = readerPrefs.fontSizeSp + 1)
                                    readerPrefs = updated
                                    GuestStorage.saveReaderPrefs(updated)
                                }
                            },
                            color = InputBg,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Box(modifier = Modifier.padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                                Text("A +", color = TextPrimary, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Text("Spasi Baris", color = TextSecondary, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(1.4f to "Rapat", 1.7f to "Normal", 2.0f to "Lega").forEach { (mult, label) ->
                            val selected = readerPrefs.lineHeightMultiplier == mult
                            Surface(
                                modifier = Modifier.weight(1f).clickable {
                                    val updated = readerPrefs.copy(lineHeightMultiplier = mult)
                                    readerPrefs = updated
                                    GuestStorage.saveReaderPrefs(updated)
                                },
                                color = if (selected) MintPrimary else InputBg,
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Box(modifier = Modifier.padding(vertical = 9.dp), contentAlignment = Alignment.Center) {
                                    Text(
                                        text = label,
                                        color = if (selected) Color.Black else TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showTextSizeDialog = false }) { Text("Selesai", color = MintPrimary, fontWeight = FontWeight.Bold) }
            }
        )
    }
}

@Composable
private fun SettingToggleCard(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = CardDark,
        shape = RoundedCornerShape(10.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                Text(text = title, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Spacer(modifier = Modifier.height(2.dp))
                Text(text = subtitle, color = TextMuted, fontSize = 11.sp, lineHeight = 15.sp)
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.Black,
                    checkedTrackColor = MintPrimary,
                    uncheckedThumbColor = TextMuted,
                    uncheckedTrackColor = InputBg
                )
            )
        }
    }
}

@Composable
private fun SettingActionCard(
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        color = CardDark,
        shape = RoundedCornerShape(10.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Spacer(modifier = Modifier.height(2.dp))
                Text(text = subtitle, color = MintSecondary, fontSize = 11.sp)
            }
            Icon(
                imageVector = LiterateIcons.ChevronRight,
                contentDescription = null,
                tint = TextMuted,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
