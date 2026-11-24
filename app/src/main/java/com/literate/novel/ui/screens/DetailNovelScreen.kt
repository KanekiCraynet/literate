package com.literate.novel.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.literate.novel.data.Novel
import com.literate.novel.data.NovelRepository
import com.literate.novel.ui.components.LiterateIcons
import com.literate.novel.ui.components.NetworkImage
import com.literate.novel.ui.components.SectionHeader
import com.literate.novel.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun DetailNovelScreen(
    novelId: String = "lotm",
    onNovelClick: (String) -> Unit = {},
    onReadChapter: (String, Int) -> Unit = { _, _ -> },
    onRateNowClick: (Novel) -> Unit = {},
    onBookmarkClick: (Novel) -> Unit = {},
    onShowMessage: (String) -> Unit = {}
) {
    val novel = NovelRepository.getNovelById(novelId) ?: NovelRepository.novels.first()
    var isSynopsisExpanded by remember(novelId) { mutableStateOf(false) }
    var showAllChaptersDialog by remember { mutableStateOf(false) }
    var showAllReviewsDialog by remember { mutableStateOf(false) }
    var revealedSpoilers by remember { mutableStateOf(setOf<String>()) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(novelId) {
        NovelRepository.loadSakuraChaptersIfNeeded(novelId)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
    ) {
        // 1. Hero Artwork Banner with Floating Book Cover & Title
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(310.dp)
            ) {
                // Background cover art with gradient overlay
                NetworkImage(
                    url = novel.coverUrl,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    showPlaceholderText = false,
                    fallbackTitle = novel.title
                )
                // Gradient scrim to pure black background
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color(0x55000000),
                                    Color(0xCC000000),
                                    BgDark
                                )
                            )
                        )
                )

                // Foreground Cover + Details
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomStart)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    // Floating Novel Cover
                    Surface(
                        modifier = Modifier
                            .width(115.dp)
                            .height(165.dp),
                        shape = RoundedCornerShape(12.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF2A364E)),
                        shadowElevation = 8.dp
                    ) {
                        NetworkImage(
                            url = novel.coverUrl,
                            contentDescription = novel.title,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    }

                    Spacer(modifier = Modifier.width(14.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        // Rating row
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Star,
                                contentDescription = null,
                                tint = GoldStar,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            if (novel.totalVotes > 0) {
                                Text(
                                    text = "${novel.rating}/5.0",
                                    color = TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "${novel.totalVotes} votes",
                                    color = TextSecondary,
                                    fontSize = 12.sp
                                )
                            } else {
                                Text(
                                    text = "Belum ada rating",
                                    color = TextSecondary,
                                    fontSize = 12.sp
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))

                        // Novel Title in single quotes as in mockup
                        Text(
                            text = "'${novel.title}'",
                            color = TextPrimary,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = 22.sp
                        )

                        Spacer(modifier = Modifier.height(4.dp))

                        Text(
                            text = "Read the Sinopsis",
                            color = Color(0xFFE5E7EB),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )

                        Spacer(modifier = Modifier.height(6.dp))

                        // Genre list
                        Text(
                            text = novel.genres.joinToString(" "),
                            color = CyanAccent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            lineHeight = 15.sp
                        )
                    }
                }
            }
        }

        // 2. Action Buttons (Mulai Baca + Rate Now & Bookmark)
        item {
            val resumeChapterNum = remember(novel.readingProgress, novel.chaptersList) {
                val savedCh = novel.readingProgress?.currentChapter
                if (savedCh != null && novel.chaptersList.any { it.number == savedCh }) {
                    savedCh
                } else {
                    novel.chaptersList.firstOrNull()?.number ?: 1
                }
            }
            val readButtonLabel = if (novel.readingProgress != null) {
                "Lanjut Baca · Ch. $resumeChapterNum"
            } else {
                "Mulai Baca · Ch. $resumeChapterNum"
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Primary Read Now Button (Mint)
                Button(
                    onClick = { onReadChapter(novel.id, resumeChapterNum) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MintPrimary,
                        contentColor = Color.Black
                    ),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(
                        imageVector = LiterateIcons.MenuBook,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = readButtonLabel,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                }

                // Secondary Row: Rate Now & Bookmark
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { onRateNowClick(novel) },
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ButtonDarkBg,
                            contentColor = TextPrimary
                        ),
                        shape = RoundedCornerShape(10.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, ButtonDarkBorder)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Star,
                            contentDescription = null,
                            tint = GoldStar,
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Rate Now",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }

                    Button(
                        onClick = { onBookmarkClick(novel) },
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ButtonDarkBg,
                            contentColor = TextPrimary
                        ),
                        shape = RoundedCornerShape(10.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, ButtonDarkBorder)
                    ) {
                        Icon(
                            imageVector = LiterateIcons.Bookmark,
                            contentDescription = null,
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Bookmark",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }
                }
            }
        }

        // 3. Status & Chapters Meta Bar
        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                color = CardDarkSecondary,
                shape = RoundedCornerShape(10.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row {
                        Text(text = "Status:  ", color = TextSecondary, fontSize = 13.sp)
                        Text(text = novel.status, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Row {
                        Text(text = "Chapters:  ", color = TextSecondary, fontSize = 13.sp)
                        Text(text = "${novel.chapters}", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // 4. Sinopsis Section
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                SectionHeader(title = "Sinopsis")
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = novel.synopsis,
                    color = Color(0xFFD1D5DB),
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    maxLines = if (isSynopsisExpanded) Int.MAX_VALUE else 5
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = if (isSynopsisExpanded) "Tampilkan Lebih Sedikit ▴" else "Tampilkan Lebih Banyak ▾",
                    color = MintSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable { isSynopsisExpanded = !isSynopsisExpanded }
                )
            }
        }

        // 5. Detail Novel Section
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                SectionHeader(title = "Detail Novel")
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = CardDark,
                    shape = RoundedCornerShape(12.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        DetailRow(label = "Penulis", value = novel.author)
                        Spacer(modifier = Modifier.height(12.dp))
                        DetailRow(label = "Bahasa Asli", value = novel.originalLanguage)
                        Spacer(modifier = Modifier.height(12.dp))
                        DetailRow(label = "Tahun Rilis", value = "${novel.releaseYear}")
                    }
                }
            }
        }

        // 6. Daftar Chapter Section
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                SectionHeader(
                    title = "Daftar Chapter",
                    trailingText = "Lihat Semua ›",
                    onTrailingClick = { showAllChaptersDialog = true }
                )
                Spacer(modifier = Modifier.height(10.dp))

                val isLoadingCh = NovelRepository.isLoadingChaptersFor(novel.id)
                if (novel.chaptersList.isEmpty()) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clickable {
                                if (!isLoadingCh) onReadChapter(novel.id, 1)
                            },
                        color = CardDark,
                        shape = RoundedCornerShape(10.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (isLoadingCh) {
                                CircularProgressIndicator(
                                    color = MintPrimary,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Memuat daftar chapter...",
                                    color = TextSecondary,
                                    fontSize = 12.sp
                                )
                            } else {
                                Text(
                                    text = "Mulai baca Chapter 1 ›",
                                    color = CyanAccent,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                } else {
                    novel.chaptersList.take(5).forEach { chapter ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .clickable {
                                    onReadChapter(novel.id, chapter.number)
                                },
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
                                    Text(
                                        text = chapter.title,
                                        color = TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = chapter.readTime,
                                        color = TextMuted,
                                        fontSize = 11.sp
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Icon(
                                    imageVector = LiterateIcons.ChevronRight,
                                    contentDescription = null,
                                    tint = CyanAccent,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // 7. Ulasan Pembaca Section
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                SectionHeader(
                    title = "Ulasan Pembaca",
                    trailingText = "Semua ›",
                    onTrailingClick = { showAllReviewsDialog = true }
                )
                Spacer(modifier = Modifier.height(10.dp))

                if (novel.reviews.isEmpty()) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onRateNowClick(novel) },
                        color = CardDark,
                        shape = RoundedCornerShape(12.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = "Belum ada ulasan untuk novel ini.",
                                color = TextSecondary,
                                fontSize = 12.sp
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Jadilah yang pertama menulis ulasan ›",
                                color = MintSecondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                } else {
                novel.reviews.take(2).forEach { review ->
                    val isHiddenSpoiler = review.isSpoiler && review.id !in revealedSpoilers
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clickable {
                                if (isHiddenSpoiler) {
                                    revealedSpoilers = revealedSpoilers + review.id
                                } else {
                                    NovelRepository.toggleReviewHelpful(novel.id, review.id)
                                    onShowMessage("Ulasan ditandai membantu")
                                }
                            },
                        color = CardDark,
                        shape = RoundedCornerShape(12.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                // Avatar circle
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .background(Color(review.avatarColor), CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = review.userName.take(1).uppercase(),
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = review.userName,
                                        color = TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Row {
                                        for (i in 1..5) {
                                            Text(
                                                text = "★",
                                                color = if (review.stars >= i) GoldStar else TextMuted,
                                                fontSize = 12.sp
                                            )
                                        }
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            if (isHiddenSpoiler) {
                                Text(
                                    text = "⚠ Ulasan mengandung spoiler · Ketuk untuk menampilkan",
                                    color = CyanAccent,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            } else {
                                Text(
                                    text = review.content,
                                    color = Color(0xFFD1D5DB),
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp
                                )
                            }
                        }
                    }
                }
                }
            }
        }

        // 8. Novel Terkait (2x2 Grid)
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                SectionHeader(title = "Novel Terkait")
                Spacer(modifier = Modifier.height(10.dp))

                val relatedNovels = NovelRepository.novels.filter { it.id != novel.id }.take(4)
                val rows = relatedNovels.chunked(2)

                rows.forEach { rowItems ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        rowItems.forEach { itemNovel ->
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { onNovelClick(itemNovel.id) },
                                color = CardDark,
                                shape = RoundedCornerShape(12.dp),
                                border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
                            ) {
                                Column(modifier = Modifier.padding(8.dp)) {
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(140.dp),
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        NetworkImage(
                                            url = itemNovel.coverUrl,
                                            contentDescription = itemNovel.title,
                                            modifier = Modifier.fillMaxSize(),
                                            contentScale = ContentScale.Crop
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = itemNovel.title,
                                        color = TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1
                                    )
                                    Spacer(modifier = Modifier.height(3.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(text = "★", color = GoldStar, fontSize = 11.sp)
                                        Spacer(modifier = Modifier.width(3.dp))
                                        Text(
                                            text = "${itemNovel.rating} · ${itemNovel.chapters} ch",
                                            color = TextSecondary,
                                            fontSize = 11.sp
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = itemNovel.status,
                                        color = CyanAccent,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = itemNovel.genres.joinToString(" · "),
                                        color = TextMuted,
                                        fontSize = 10.sp,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 9. Populer Minggu Ini
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                SectionHeader(title = "Populer Minggu Ini")
                Spacer(modifier = Modifier.height(10.dp))

                val topPopular = NovelRepository.novels.firstOrNull { it.weeklyRank == 1 } ?: novel
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onNovelClick(topPopular.id) },
                    color = CardDark,
                    shape = RoundedCornerShape(12.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "#1",
                            color = Color(0xFF6B7280),
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Black,
                            modifier = Modifier.padding(horizontal = 8.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Surface(
                            modifier = Modifier
                                .size(width = 36.dp, height = 48.dp),
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            NetworkImage(
                                url = topPopular.coverUrl,
                                contentDescription = topPopular.title,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop,
                                showPlaceholderText = false
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = topPopular.title,
                                color = TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "${topPopular.rating} ★ · ${topPopular.totalVotes} votes",
                                color = TextSecondary,
                                fontSize = 11.sp
                            )
                        }
                        Surface(
                            color = CardDarkSecondary,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = topPopular.status,
                                color = TextPrimary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(30.dp))
        }
    }

    // All Chapters Dialog (Scrollable & Paginated — tapping any chapter opens ReaderScreen)
    if (showAllChaptersDialog) {
        AlertDialog(
            onDismissRequest = { showAllChaptersDialog = false },
            containerColor = CardDark,
            title = {
                Text(
                    text = "Daftar Chapter (${novel.chaptersList.size} / ${novel.chapters} ch)",
                    color = TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Ketuk chapter untuk langsung membaca:",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(novel.chaptersList) { ch ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        showAllChaptersDialog = false
                                        onReadChapter(novel.id, ch.number)
                                    },
                                color = InputBg,
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = ch.title,
                                            color = TextPrimary,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 2
                                        )
                                        Text(
                                            text = "${ch.reads} · ${ch.readTime}",
                                            color = TextMuted,
                                            fontSize = 11.sp
                                        )
                                    }
                                    Icon(
                                        imageVector = LiterateIcons.ChevronRight,
                                        contentDescription = null,
                                        tint = CyanAccent,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                        if (NovelRepository.hasMoreChapters(novel.id)) {
                            item {
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            scope.launch {
                                                NovelRepository.loadSakuraChaptersIfNeeded(novel.id, loadNextPage = true)
                                            }
                                        },
                                    color = ButtonDarkBg,
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 10.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = if (NovelRepository.isLoadingChaptersFor(novel.id)) "Memuat chapter..." else "Muat Chapter Berikutnya ›",
                                            color = CyanAccent,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAllChaptersDialog = false }) {
                    Text("Tutup", color = CyanAccent)
                }
            }
        )
    }

    // All Reviews Dialog
    if (showAllReviewsDialog) {
        AlertDialog(
            onDismissRequest = { showAllReviewsDialog = false },
            containerColor = CardDark,
            title = {
                Text(
                    text = "Semua Ulasan (${novel.reviews.size})",
                    color = TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    novel.reviews.forEach { rev ->
                        val hidden = rev.isSpoiler && rev.id !in revealedSpoilers
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (hidden) revealedSpoilers = revealedSpoilers + rev.id
                                    else {
                                        NovelRepository.toggleReviewHelpful(novel.id, rev.id)
                                        onShowMessage("Ditandai membantu")
                                    }
                                },
                            color = InputBg,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(text = rev.userName, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                    Text(text = "★ ${rev.stars}", color = GoldStar, fontSize = 12.sp)
                                }
                                if (!rev.progressTag.isNullOrBlank()) {
                                    Text(text = rev.progressTag, color = CyanAccent, fontSize = 10.sp)
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = if (hidden) "⚠ Spoiler · Ketuk untuk membuka" else rev.content,
                                    color = if (hidden) CyanAccent else TextSecondary,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showAllReviewsDialog = false
                    onRateNowClick(novel)
                }) {
                    Text("Tulis Ulasan", color = MintPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAllReviewsDialog = false }) {
                    Text("Tutup", color = TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, color = TextSecondary, fontSize = 13.sp)
        Text(text = value, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

