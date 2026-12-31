package com.literate.novel.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.os.Environment
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.literate.novel.ui.viewmodel.PrivasiViewModel
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import com.literate.novel.ui.components.LiterateIcons
import com.literate.novel.ui.components.SectionHeader
import com.literate.novel.ui.theme.*

@Composable
fun PrivasiScreen(
    onBackClick: () -> Unit = {},
    onShowMessage: (String) -> Unit = {}
) {
    val context = LocalContext.current
    // Migrated screen: state lives in PrivasiViewModel, this composable
    // only renders UiState and forwards events. Writing the export
    // file stays here because it needs a Context; it uses
    // applicationContext, never the Activity.
    val appContext = context.applicationContext
    val viewModel: PrivasiViewModel = viewModel()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    // Activity-scoped ViewModel outlives this visit; reload on entry so
    // cloud-synced settings are not masked by a stale copy.
    LaunchedEffect(Unit) { viewModel.onRefresh() }
    val visibility = uiState.settings.profileVisibility
    val showLibrary = uiState.settings.showLibrary
    val showProgress = uiState.settings.showReadingProgress
    val isSaved = uiState.isSaved
    val activeInfoDialog = uiState.activeInfoDialog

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
                text = "Privasi",
                color = TextPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Tentukan apa yang dapat dilihat pembaca lain.",
                color = TextSecondary,
                fontSize = 13.sp
            )
            Spacer(modifier = Modifier.height(16.dp))
        }

        item {
            SectionHeader(title = "Visibilitas Profil")
            Spacer(modifier = Modifier.height(10.dp))

            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = CardDark,
                shape = RoundedCornerShape(12.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "Siapa yang bisa melihat profilmu?",
                        color = TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {

                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .semantics(mergeDescendants = true) { role = Role.RadioButton; selected = visibility == "Publik" }
                                .clickable { viewModel.onVisibilityChange("Publik") },
                            color = if (visibility == "Publik") MintPrimary else InputBg,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = "•  Publik",
                                    color = if (visibility == "Publik") Color.Black else Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .semantics(mergeDescendants = true) { role = Role.RadioButton; selected = visibility == "Privat" }
                                .clickable { viewModel.onVisibilityChange("Privat") },
                            color = if (visibility == "Privat") MintPrimary else InputBg,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = "○  Privat",
                                    color = if (visibility == "Privat") Color.Black else Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = if (visibility == "Publik") "Publik: profil bisa dilihat semua pembaca." else "Privat: profil hanya bisa dilihat oleh kamu.",
                        color = TextMuted,
                        fontSize = 11.sp
                    )
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        item {
            SectionHeader(title = "Aktivitas & Koleksi")
            Spacer(modifier = Modifier.height(10.dp))

            PrivacyToggleCard(
                title = "Tampilkan Perpustakaan",
                subtitle = "Izinkan pembaca lain melihat koleksimu.",
                checked = showLibrary,
                onCheckedChange = { viewModel.onShowLibraryChange(it) }
            )
            Spacer(modifier = Modifier.height(6.dp))
            PrivacyToggleCard(
                title = "Tampilkan Progres Bacaan",
                subtitle = "Bagikan novel dan progres yang sedang dibaca.",
                checked = showProgress,
                onCheckedChange = { viewModel.onShowProgressChange(it) }
            )
            Spacer(modifier = Modifier.height(16.dp))
        }

        item {
            SectionHeader(title = "Data & Keamanan")
            Spacer(modifier = Modifier.height(10.dp))

            PrivacyLinkItem(
                title = "Unduh Data Saya",
                subtitle = "Dapatkan salinan profil dan koleksi.",
                onClick = { viewModel.onInfoDialogShown("download") }
            )
            Spacer(modifier = Modifier.height(6.dp))
            PrivacyLinkItem(
                title = "Akun Diblokir",
                subtitle = "Kelola pembaca yang kamu blokir.",
                onClick = { viewModel.onInfoDialogShown("blocked") }
            )
            Spacer(modifier = Modifier.height(6.dp))
            PrivacyLinkItem(
                title = "Kebijakan Privasi",
                subtitle = "Pelajari bagaimana data kamu digunakan.",
                onClick = { viewModel.onInfoDialogShown("policy") }
            )
            Spacer(modifier = Modifier.height(20.dp))

            Button(
                onClick = {
                    viewModel.onSaveClick()
                    onShowMessage("Pengaturan privasi disimpan!")
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MintPrimary,
                    contentColor = Color.Black
                ),
                shape = RoundedCornerShape(23.dp)
            ) {
                Text(
                    text = if (isSaved) "Pengaturan Disimpan!" else "Simpan Pengaturan",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = "Pengaturan privasi tidak menghapus koleksi bacaanmu.",
                color = TextMuted,
                fontSize = 11.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
        }
    }

    if (activeInfoDialog != null) {
        val exportData = uiState.exportData
        val (dialogTitle, dialogBody) = when (activeInfoDialog) {
            "download" -> "Unduh Data Saya" to "Ringkasan data akun kamu:\n• Profil: ${exportData.name} (${exportData.username})\n• Koleksi Novel: ${exportData.novelCount} novel\n• Koleksi Komik: ${exportData.comicCount} komik\n\nFile JSON akan disimpan ke folder Unduhan aplikasi."
            "blocked" -> "Akun Diblokir" to "Saat ini kamu belum memblokir akun pembaca mana pun."
            else -> "Literate Privacy Policy" to "Literate respects your privacy. Your profile details, digital bookshelves, and reading history are stored locally on your device solely to personalize your reading experience and are never sold or shared with third parties."
        }
        AlertDialog(
            onDismissRequest = { viewModel.onInfoDialogDismissed() },
            containerColor = CardDark,
            title = { Text(dialogTitle, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = { Text(dialogBody, color = TextSecondary, fontSize = 13.sp, lineHeight = 19.sp) },
            confirmButton = {
                TextButton(onClick = {
                    if (activeInfoDialog == "download") {
                        try {
                            val exportObj = JSONObject().apply {
                                put("name", exportData.name)
                                put("username", exportData.username)
                                put("email", exportData.email)
                                put("bio", exportData.bio)
                                put("novels", JSONArray(exportData.novelTitles))
                                put("comics", JSONArray(exportData.comicTitles))
                            }
                            val dir = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: appContext.filesDir
                            val outFile = File(dir, "literate_data_${System.currentTimeMillis()}.json")
                            outFile.writeText(exportObj.toString(2))
                            onShowMessage("Data disimpan ke ${outFile.name}")
                        } catch (_: Exception) {
                            onShowMessage("Gagal mengekspor data akun.")
                        }
                    }
                    viewModel.onInfoDialogDismissed()
                }) {
                    Text(if (activeInfoDialog == "download") "Unduh Sekarang" else "Tutup", color = MintPrimary, fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}

@Composable
private fun PrivacyToggleCard(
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
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = TextMuted,
                    fontSize = 11.sp
                )
            }
            Switch(
                modifier = Modifier.minimumInteractiveComponentSize().semantics { contentDescription = title },
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = BgDark,
                    checkedTrackColor = MintPrimary,
                    uncheckedThumbColor = TextMuted,
                    uncheckedTrackColor = ButtonDarkBg
                )
            )
        }
    }
}

@Composable
private fun PrivacyLinkItem(title: String, subtitle: String, onClick: () -> Unit = {}) {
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
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = TextMuted,
                    fontSize = 11.sp
                )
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

