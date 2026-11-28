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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.os.Environment
import androidx.compose.ui.platform.LocalContext
import com.literate.novel.data.BookshelfType
import com.literate.novel.data.ComicRepository
import com.literate.novel.data.NovelRepository
import com.literate.novel.data.SupabaseSync
import kotlinx.coroutines.launch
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
    val initial = NovelRepository.privacySettings
    var visibility by remember { mutableStateOf(initial.profileVisibility) }
    var showLibrary by remember { mutableStateOf(initial.showLibrary) }
    var showProgress by remember { mutableStateOf(initial.showReadingProgress) }
    var showRating by remember { mutableStateOf(initial.showRatingAndReview) }
    var isSaved by remember { mutableStateOf(false) }
    var activeInfoDialog by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var emailMfaEnabled by remember { mutableStateOf(SupabaseSync.isEmailMfaEnabled) }

    val savePrivacyNow: () -> Unit = {
        NovelRepository.updatePrivacySettings(
            initial.copy(
                profileVisibility = visibility,
                showLibrary = showLibrary,
                showReadingProgress = showProgress,
                showRatingAndReview = showRating
            )
        )
        isSaved = false
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            .padding(horizontal = 16.dp)
    ) {
        // 1. Back link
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

        // 2. Title & Subtitle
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

        // 3. Section: Visibilitas Profil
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
                        // Publik Option
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .height(38.dp)
                                .clickable { visibility = "Publik"; savePrivacyNow() },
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

                        // Privat Option
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .height(38.dp)
                                .clickable { visibility = "Privat"; savePrivacyNow() },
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

        // 4. Section: Aktivitas & Koleksi
        item {
            SectionHeader(title = "Aktivitas & Koleksi")
            Spacer(modifier = Modifier.height(10.dp))

            PrivacyToggleCard(
                title = "Tampilkan Perpustakaan",
                subtitle = "Izinkan pembaca lain melihat koleksimu.",
                checked = showLibrary,
                onCheckedChange = { showLibrary = it; savePrivacyNow() }
            )
            Spacer(modifier = Modifier.height(6.dp))
            PrivacyToggleCard(
                title = "Tampilkan Progres Bacaan",
                subtitle = "Bagikan novel dan progres yang sedang dibaca.",
                checked = showProgress,
                onCheckedChange = { showProgress = it; savePrivacyNow() }
            )
            Spacer(modifier = Modifier.height(16.dp))
        }

        // 5. Section: Data & Keamanan
        item {
            SectionHeader(title = "Data & Keamanan")
            Spacer(modifier = Modifier.height(10.dp))

            PrivacyToggleCard(
                title = "Verifikasi 2 Langkah",
                subtitle = "Kirim kode OTP 6 digit ke email setiap kali login.",
                checked = emailMfaEnabled,
                onCheckedChange = { enabled ->
                    if (!SupabaseSync.hasSession) {
                        onShowMessage("Masuk dengan akun Supabase terlebih dahulu.")
                    } else {
                        emailMfaEnabled = enabled
                        scope.launch {
                            SupabaseSync.setEmailMfaEnabled(enabled)
                                .onSuccess {
                                    onShowMessage(if (enabled) "MFA Email diaktifkan!" else "MFA Email dinonaktifkan.")
                                }
                                .onFailure { err ->
                                    emailMfaEnabled = !enabled
                                    onShowMessage(err.message ?: "Gagal mengubah pengaturan MFA.")
                                }
                        }
                    }
                }
            )
            Spacer(modifier = Modifier.height(6.dp))
            PrivacyLinkItem(
                title = "Unduh Data Saya",
                subtitle = "Dapatkan salinan profil dan koleksi.",
                onClick = { activeInfoDialog = "download" }
            )
            Spacer(modifier = Modifier.height(6.dp))
            PrivacyLinkItem(
                title = "Akun Diblokir",
                subtitle = "Kelola pembaca yang kamu blokir.",
                onClick = { activeInfoDialog = "blocked" }
            )
            Spacer(modifier = Modifier.height(6.dp))
            PrivacyLinkItem(
                title = "Kebijakan Privasi",
                subtitle = "Pelajari bagaimana data kamu digunakan.",
                onClick = { activeInfoDialog = "policy" }
            )
            Spacer(modifier = Modifier.height(20.dp))

            // Simpan Pengaturan Button
            Button(
                onClick = {
                    NovelRepository.updatePrivacySettings(
                        initial.copy(
                            profileVisibility = visibility,
                            showLibrary = showLibrary,
                            showReadingProgress = showProgress,
                            showRatingAndReview = showRating
                        )
                    )
                    isSaved = true
                    onShowMessage("Pengaturan privasi disimpan!")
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
        val comicCollectionCount = BookshelfType.entries.sumOf { ComicRepository.getBookmarkedComics(it).size }
        val (dialogTitle, dialogBody) = when (activeInfoDialog) {
            "download" -> "Unduh Data Saya" to "Ringkasan data akun kamu:\n• Profil: ${NovelRepository.userProfile.name} (${NovelRepository.userProfile.username})\n• Koleksi Novel: ${NovelRepository.collectionCount} novel\n• Koleksi Komik: $comicCollectionCount komik\n\nFile JSON akan disimpan ke folder Unduhan aplikasi."
            "blocked" -> "Akun Diblokir" to "Saat ini kamu belum memblokir akun pembaca mana pun."
            else -> "Literate Privacy Policy" to "Literate respects your privacy. Your profile details, digital bookshelves, and reading history are stored locally on your device solely to personalize your reading experience and are never sold or shared with third parties."
        }
        AlertDialog(
            onDismissRequest = { activeInfoDialog = null },
            containerColor = CardDark,
            title = { Text(dialogTitle, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = { Text(dialogBody, color = TextSecondary, fontSize = 13.sp, lineHeight = 19.sp) },
            confirmButton = {
                TextButton(onClick = {
                    if (activeInfoDialog == "download") {
                        try {
                            val exportObj = JSONObject().apply {
                                put("name", NovelRepository.userProfile.name)
                                put("username", NovelRepository.userProfile.username)
                                put("email", NovelRepository.userProfile.email)
                                put("bio", NovelRepository.userProfile.bio)
                                put("novels", JSONArray(NovelRepository.novels.filter { it.bookshelf != null }.map { it.title }))
                                val comics = BookshelfType.entries.flatMap { ComicRepository.getBookmarkedComics(it) }.distinctBy { it.id }
                                put("comics", JSONArray(comics.map { it.title }))
                            }
                            val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
                            val outFile = File(dir, "literate_data_${System.currentTimeMillis()}.json")
                            outFile.writeText(exportObj.toString(2))
                            onShowMessage("Data disimpan ke ${outFile.name}")
                        } catch (_: Exception) {
                            onShowMessage("Gagal mengekspor data akun.")
                        }
                    }
                    activeInfoDialog = null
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

