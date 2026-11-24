package com.literate.novel.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.literate.novel.data.BookshelfType
import com.literate.novel.data.Novel
import com.literate.novel.data.NovelRepository
import com.literate.novel.ui.components.LiterateIcons
import com.literate.novel.ui.components.NetworkImage
import com.literate.novel.ui.components.SectionHeader
import com.literate.novel.ui.theme.*

@Composable
fun PerpustakaanScreen(
    onNovelClick: (String) -> Unit = {},
    onReadChapter: (String, Int) -> Unit = { _, _ -> },
    onReviewClick: (Novel) -> Unit = {},
    onBookmarkClick: (Novel) -> Unit = {},
    onManageSavedClick: () -> Unit = {}
) {
    var selectedFilterIndex by remember { mutableStateOf(0) }
    var showManageSavedDialog by remember { mutableStateOf(false) }

    val collectionCount = NovelRepository.collectionCount
    val savedCount = NovelRepository.savedCount
    val ratedCount = NovelRepository.ratedCount
    val filters = listOf("Semua ($collectionCount)", "Disimpan ($savedCount)", "Dirating")

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            .padding(horizontal = 16.dp)
    ) {
        // 1. Header Title & Subtitle
        item {
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "Perpustakaan",
                color = TextPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Semua ceritamu, tersimpan di satu tempat.",
                color = TextSecondary,
                fontSize = 13.sp
            )
            Spacer(modifier = Modifier.height(16.dp))
        }

        // 2. Dual Stats Container (5 Koleksi | 1 Dirating)
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = CardDark,
                shape = RoundedCornerShape(14.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Left: Koleksi
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = "$collectionCount",
                            color = TextPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Koleksi",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    }

                    // Divider
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .height(36.dp)
                            .background(DividerDark)
                    )

                    // Right: Dirating
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = "$ratedCount",
                            color = TextPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Dirating",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // 3. Filter Pills [Semua (N)], [Disimpan (N)], [Dirating]
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                filters.forEachIndexed { idx, filter ->
                    val isSelected = selectedFilterIndex == idx
                    Surface(
                        modifier = Modifier.clickable { selectedFilterIndex = idx },
                        color = if (isSelected) MintPrimary else ButtonDarkBg,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = filter,
                            color = if (isSelected) Color.Black else Color.White,
                            fontSize = 12.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(20.dp))
        }

        // 4. Section: Lanjutkan Membaca
        if (selectedFilterIndex != 1) {
            item {
                SectionHeader(title = "Lanjutkan Membaca")
                Spacer(modifier = Modifier.height(10.dp))
            }

            val readingNovels = NovelRepository.novels.filter { it.bookshelf == BookshelfType.CURRENTLY_READING }
            if (readingNovels.isEmpty()) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = CardDark,
                        shape = RoundedCornerShape(12.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
                    ) {
                        Text(
                            text = "Belum ada novel yang sedang dibaca. Buka novel apa saja lalu ketuk Mulai Baca!",
                            color = TextMuted,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
            }
            items(readingNovels.size) { index ->
                val novel = readingNovels[index]
                val progress = novel.readingProgress
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 5.dp)
                        .clickable { onNovelClick(novel.id) },
                    color = CardDark,
                    shape = RoundedCornerShape(12.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        // Top row: SEDANG DIBACA + menu
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "SEDANG DIBACA",
                                color = MintSecondary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.5.sp
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = "Baca ›",
                                    color = MintPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.clickable {
                                        val ch = progress?.currentChapter?.takeIf { c ->
                                            novel.chaptersList.any { it.number == c }
                                        } ?: 1
                                        onReadChapter(novel.id, ch)
                                    }
                                )
                                Icon(
                                    imageVector = LiterateIcons.MoreHoriz,
                                    contentDescription = "Atur rak buku",
                                    tint = TextMuted,
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clickable { onBookmarkClick(novel) }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        // Middle row: Thumbnail + Details
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                modifier = Modifier.size(width = 48.dp, height = 66.dp),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                NetworkImage(
                                    url = novel.coverUrl,
                                    contentDescription = novel.title,
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = novel.title,
                                    color = TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(text = "★", color = GoldStar, fontSize = 11.sp)
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text(text = "${novel.rating}", color = GoldStar, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(text = novel.status, color = CyanAccent, fontSize = 11.sp)
                                }
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = progress?.lastReadText ?: "Terakhir dibaca hari ini",
                                    color = TextMuted,
                                    fontSize = 11.sp
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // Bottom progress row: Chapter X / Y and percentage
                        if (progress != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Chapter ${progress.currentChapter} / ${progress.totalChapters}",
                                    color = TextSecondary,
                                    fontSize = 11.sp
                                )
                                Text(
                                    text = "${progress.percentage}%",
                                    color = TextSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            // Custom progress line
                            LinearProgressIndicator(
                                progress = { progress.percentage / 100f },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(2.dp)),
                                color = MintPrimary,
                                trackColor = ButtonDarkBg
                            )
                        }
                    }
                }
            }
            item { Spacer(modifier = Modifier.height(16.dp)) }
        }

        // 5. Section: Disimpan untuk Nanti
        if (selectedFilterIndex != 2) {
            item {
                SectionHeader(
                    title = "Disimpan untuk Nanti",
                    trailingText = "Kelola ›",
                    onTrailingClick = { showManageSavedDialog = true }
                )
                Spacer(modifier = Modifier.height(10.dp))
            }

            val savedNovels = NovelRepository.novels.filter { it.bookshelf == BookshelfType.WANT_TO_READ }
            if (savedNovels.isEmpty()) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = CardDark,
                        shape = RoundedCornerShape(12.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
                    ) {
                        Text(
                            text = "Belum ada novel disimpan. Ketuk Bookmark di halaman detail novel untuk menyimpan.",
                            color = TextMuted,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
            }
            items(savedNovels.size) { index ->
                val novel = savedNovels[index]
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .clickable { onNovelClick(novel.id) },
                    color = CardDark,
                    shape = RoundedCornerShape(12.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            modifier = Modifier.size(width = 48.dp, height = 66.dp),
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            NetworkImage(
                                url = novel.coverUrl,
                                contentDescription = novel.title,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = novel.title,
                                color = TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(text = "★", color = GoldStar, fontSize = 11.sp)
                                Spacer(modifier = Modifier.width(3.dp))
                                Text(text = "${novel.rating}", color = GoldStar, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(text = novel.status, color = CyanAccent, fontSize = 11.sp)
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(text = "· ${novel.chapters} ch", color = TextMuted, fontSize = 11.sp)
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Belum dibaca · Ada di daftar bacaanmu",
                                color = TextMuted,
                                fontSize = 11.sp
                            )
                        }
                        Icon(
                            imageVector = LiterateIcons.ChevronRight,
                            contentDescription = null,
                            tint = TextMuted,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
            item { Spacer(modifier = Modifier.height(16.dp)) }
        }

        // 6. Section: Selesai Dibaca
        if (selectedFilterIndex != 1) {
            item {
                SectionHeader(title = "Selesai Dibaca")
                Spacer(modifier = Modifier.height(10.dp))

                val finishedNovels = NovelRepository.novels.filter { it.bookshelf == BookshelfType.READ }
                if (finishedNovels.isEmpty()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = CardDark,
                        shape = RoundedCornerShape(12.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
                    ) {
                        Text(
                            text = "Belum ada novel yang selesai dibaca.",
                            color = TextMuted,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(30.dp))
                } else {
                val finishedNovel = finishedNovels.first()

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    color = CardDark,
                    shape = RoundedCornerShape(12.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onNovelClick(finishedNovel.id) },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                modifier = Modifier.size(width = 48.dp, height = 66.dp),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                NetworkImage(
                                    url = finishedNovel.coverUrl,
                                    contentDescription = finishedNovel.title,
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = finishedNovel.title,
                                    color = TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(3.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(text = "★", color = GoldStar, fontSize = 11.sp)
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text(text = "${finishedNovel.rating}", color = GoldStar, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(text = finishedNovel.status, color = CyanAccent, fontSize = 11.sp)
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(text = "· ${finishedNovel.chapters} ch", color = TextMuted, fontSize = 11.sp)
                                }
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "1200 / 1200 chapters · 100% selesai",
                                    color = TextMuted,
                                    fontSize = 11.sp
                                )
                            }
                            Icon(
                                imageVector = LiterateIcons.ChevronRight,
                                contentDescription = null,
                                tint = TextMuted,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        HorizontalDivider(color = DividerDark, thickness = 0.5.dp)
                        Spacer(modifier = Modifier.height(10.dp))

                        // Bottom action: Bacaan dituntaskan + Beri Ulasan ›
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = TextMuted,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Bacaan dituntaskan",
                                    color = TextMuted,
                                    fontSize = 12.sp
                                )
                            }
                            Text(
                                text = "Beri Ulasan ›",
                                color = MintSecondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.clickable { onReviewClick(finishedNovel) }
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(30.dp))
                }
            }
        }
    }

    if (showManageSavedDialog) {
        val savedNovels = NovelRepository.novels.filter { it.bookshelf == BookshelfType.WANT_TO_READ }
        AlertDialog(
            onDismissRequest = { showManageSavedDialog = false },
            containerColor = CardDark,
            title = {
                Text("Kelola Disimpan untuk Nanti", color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (savedNovels.isEmpty()) {
                        Text("Belum ada novel di daftar simpan.", color = TextSecondary, fontSize = 13.sp)
                    } else {
                        savedNovels.forEach { n ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        showManageSavedDialog = false
                                        onBookmarkClick(n)
                                    },
                                color = InputBg,
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(n.title, color = TextPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                    Text("Ubah ›", color = CyanAccent, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showManageSavedDialog = false }) {
                    Text("Selesai", color = MintPrimary, fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}

