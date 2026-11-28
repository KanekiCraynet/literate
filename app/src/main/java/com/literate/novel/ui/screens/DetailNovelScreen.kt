package com.literate.novel.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.literate.novel.data.AutoTranslator
import com.literate.novel.data.DownloadManager
import com.literate.novel.data.Novel
import com.literate.novel.data.NovelRepository
import com.literate.novel.ui.components.LiterateIcons
import com.literate.novel.ui.components.NetworkImage
import com.literate.novel.ui.components.SectionHeader
import com.literate.novel.ui.components.StarDisplay
import com.literate.novel.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun DetailNovelScreen(
    novelId: String = "lotm",
    onBackClick: () -> Unit = {},
    onNovelClick: (String) -> Unit = {},
    onReadChapter: (String, Int) -> Unit = { _, _ -> },
    onRateNowClick: (Novel) -> Unit = {},
    onBookmarkClick: (Novel) -> Unit = {},
    onShowMessage: (String) -> Unit = {}
) {
    BackHandler(onBack = onBackClick)

    val novel = NovelRepository.getNovelById(novelId) ?: NovelRepository.novels.first()
    var isSynopsisExpanded by remember(novelId) { mutableStateOf(false) }
    var showAllChaptersDialog by remember { mutableStateOf(false) }
    var showAllReviewsDialog by remember { mutableStateOf(false) }
    var revealedSpoilers by remember { mutableStateOf(setOf<String>()) }
    var commentDraft by remember(novelId) { mutableStateOf("") }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var inlineChapterQuery by remember(novelId) { mutableStateOf("") }
    var inlineChapterLimit by remember(novelId) { mutableIntStateOf(20) }
    val inlineFilteredChapters = remember(novel.chaptersList, inlineChapterQuery) {
        val q = inlineChapterQuery.trim()
        if (q.isBlank()) novel.chaptersList
        else novel.chaptersList.filter {
            it.title.contains(q, ignoreCase = true) ||
                it.number.toString().contains(q)
        }
    }
    val inlineDisplayedChapters = remember(inlineFilteredChapters, inlineChapterQuery, inlineChapterLimit) {
        if (inlineChapterQuery.isBlank()) inlineFilteredChapters.take(inlineChapterLimit)
        else inlineFilteredChapters.take(40)
    }
    val isLoadingCh = NovelRepository.isLoadingChaptersFor(novel.id)

    LaunchedEffect(novelId) {
        listState.scrollToItem(0)
        NovelRepository.loadSakuraChaptersIfNeeded(novelId)
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
    ) {
        // 1. Hero Artwork Banner with Floating Book Cover & Title
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(300.dp)
            ) {
                NetworkImage(
                    url = novel.coverUrl,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    showPlaceholderText = false,
                    fallbackTitle = novel.originalTitle.ifBlank { novel.title },
                    highRes = true
                )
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

                // Clean translucent back button
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(14.dp)
                        .size(36.dp)
                        .clickable(onClick = onBackClick),
                    color = Color(0x88000000),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Kembali",
                            tint = TextPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                // Foreground Cover + Details
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomStart)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    Surface(
                        modifier = Modifier
                            .width(106.dp)
                            .height(154.dp),
                        shape = RoundedCornerShape(8.dp),
                        shadowElevation = 8.dp
                    ) {
                        NetworkImage(
                            url = novel.coverUrl,
                            contentDescription = novel.title,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                            fallbackTitle = novel.originalTitle.ifBlank { novel.title }
                        )
                    }

                    Spacer(modifier = Modifier.width(14.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = novel.title,
                            color = TextPrimary,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = 23.sp
                        )

                        Spacer(modifier = Modifier.height(4.dp))

                        Text(
                            text = "${novel.status} · ${novel.chapters} chapter",
                            color = CyanAccent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )

                        Spacer(modifier = Modifier.height(4.dp))

                        Text(
                            text = novel.genres.map { NovelRepository.normalizeGenreLabel(it) }.filter { it.isNotBlank() }.distinct().take(4).joinToString(" · "),
                            color = TextSecondary,
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        )

                        Spacer(modifier = Modifier.height(4.dp))

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = novel.author,
                                color = TextMuted,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                        }
                    }
                }
            }
        }

        // 2. Action Buttons (Borderless Clean Buttons)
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

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { onReadChapter(novel.id, resumeChapterNum) },
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MintPrimary,
                        contentColor = Color.Black
                    ),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = readButtonLabel,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Button(
                    onClick = { onBookmarkClick(novel) },
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CardDarkSecondary,
                        contentColor = TextPrimary
                    ),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp)
                ) {
                    Icon(
                        imageVector = if (novel.bookshelf != null) LiterateIcons.Bookmark else LiterateIcons.BookmarkBorder,
                        contentDescription = null,
                        tint = if (novel.bookshelf != null) MintPrimary else TextPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (novel.bookshelf != null) "Disimpan" else "Simpan",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // 3. Status & Chapters Meta Strip (Borderless)
        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                color = CardDark,
                shape = RoundedCornerShape(12.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row {
                        Text(text = "Status  ", color = TextMuted, fontSize = 12.sp)
                        Text(text = novel.status, color = CyanAccent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Row {
                        Text(text = "Total Bab  ", color = TextMuted, fontSize = 12.sp)
                        Text(text = "${novel.chapters}", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // 4. Sinopsis Section
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                SectionHeader(title = "Sinopsis")
                Spacer(modifier = Modifier.height(8.dp))
                val needsSynopsisTranslation = remember(novel.id, novel.synopsis) {
                    val raw = novel.synopsis.trim()
                    val hasForeign = raw.contains(Regex("""[\u3040-\u30FF\u4E00-\u9FFF\uAC00-\uD7AF]"""))
                    val looksEn = !hasForeign &&
                        (novel.originalLanguage.contains("EN", ignoreCase = true) ||
                            Regex("""\b(the|and|with|his|her|into|world|after|that|from)\b""", RegexOption.IGNORE_CASE)
                                .findAll(raw).count() >= 3)
                    raw.isNotBlank() && (hasForeign || looksEn)
                }
                var displaySynopsis by remember(novel.id, novel.synopsis) {
                    val cached = com.literate.novel.data.LiterateCache.getCachedApiResponse("tr_id_v5_syn_${novel.id}", allowExpired = true)
                    mutableStateOf(
                        when {
                            !cached.isNullOrBlank() -> cached
                            novel.synopsis.isBlank() || novel.synopsis.startsWith("Light Novel lengkap") -> "Memuat sinopsis..."
                            needsSynopsisTranslation -> "Memuat sinopsis..."
                            else -> novel.synopsis
                        }
                    )
                }
                LaunchedEffect(novel.id, novel.synopsis, needsSynopsisTranslation) {
                    if (needsSynopsisTranslation) {
                        val tr = AutoTranslator.translateEnToId(novel.synopsis.trim(), cacheKey = "syn_${novel.id}").trim()
                        displaySynopsis = tr.ifBlank { novel.synopsis }
                    }
                }
                Text(
                    text = displaySynopsis,
                    color = Color(0xFFD4D4D8),
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    maxLines = if (isSynopsisExpanded) Int.MAX_VALUE else 4,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = if (isSynopsisExpanded) "Tampilkan lebih sedikit" else "Selengkapnya",
                    color = MintSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.clickable { isSynopsisExpanded = !isSynopsisExpanded }
                )
            }
        }

        // 5. Detail Novel Section (Borderless Card)
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                SectionHeader(title = "Informasi")
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = CardDark,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        DetailRow(label = "Penulis", value = novel.author)
                        HorizontalDivider(color = DividerDark, thickness = 0.5.dp, modifier = Modifier.padding(vertical = 10.dp))
                        DetailRow(label = "Bahasa", value = novel.originalLanguage)
                        HorizontalDivider(color = DividerDark, thickness = 0.5.dp, modifier = Modifier.padding(vertical = 10.dp))
                        DetailRow(label = "Tahun Rilis", value = "${novel.releaseYear}")
                    }
                }
            }
        }

        // 6. Daftar Chapter Section (Aligned with ComicDetailModal: inline search + individual cards)
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                SectionHeader(
                    title = "Daftar Chapter (${novel.chaptersList.size})",
                    trailingText = if (novel.chaptersList.size > 20) "Semua" else null,
                    onTrailingClick = { showAllChaptersDialog = true }
                )
                Spacer(modifier = Modifier.height(10.dp))
                if (novel.chaptersList.size > 15) {
                    OutlinedTextField(
                        value = inlineChapterQuery,
                        onValueChange = { inlineChapterQuery = it },
                        placeholder = {
                            Text(
                                text = "Cari nomor chapter...",
                                color = TextMuted,
                                fontSize = 12.sp
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = "Cari Chapter",
                                tint = TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        trailingIcon = {
                            if (inlineChapterQuery.isNotEmpty()) {
                                IconButton(onClick = { inlineChapterQuery = "" }) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Hapus",
                                        tint = TextMuted,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(8.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = CardDark,
                            unfocusedContainerColor = CardDark,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary,
                            focusedBorderColor = MintPrimary,
                            unfocusedBorderColor = Color.Transparent
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }
        }

        if (isLoadingCh && novel.chaptersList.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = MintPrimary, strokeWidth = 2.dp)
                }
            }
        } else if (novel.chaptersList.isEmpty()) {
            item {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clickable { onReadChapter(novel.id, 1) },
                    color = CardDark,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = "Mulai baca Chapter 1",
                        color = MintSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp)
                    )
                }
            }
        } else {
            items(inlineDisplayedChapters, key = { "inline_${it.number}" }) { chapter ->
                val isDl = DownloadManager.isNovelChapterDownloaded(novel.id, chapter.number)
                val isDlNow = DownloadManager.isNovelChapterDownloading(novel.id, chapter.number)
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clickable { onReadChapter(novel.id, chapter.number) },
                    color = CardDark,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = chapter.title,
                                color = TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = if (isDl) "Tersimpan offline · ${chapter.readTime}" else chapter.readTime,
                                color = if (isDl) MintPrimary else TextMuted,
                                fontSize = 11.sp
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            modifier = Modifier
                                .size(32.dp)
                                .clickable {
                                    if (!isDl && !isDlNow) {
                                        scope.launch {
                                            val ok = DownloadManager.downloadNovelChapter(novel.id, chapter)
                                            onShowMessage(
                                                if (ok) "${chapter.title} berhasil diunduh!"
                                                else "Gagal mengunduh ${chapter.title}"
                                            )
                                        }
                                    }
                                },
                            color = if (isDl) MintPrimary.copy(alpha = 0.16f) else InputBg,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                when {
                                    isDlNow -> CircularProgressIndicator(
                                        color = MintPrimary,
                                        strokeWidth = 1.5.dp,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    isDl -> Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = "Tersimpan",
                                        tint = MintPrimary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    else -> Icon(
                                        imageVector = LiterateIcons.Download,
                                        contentDescription = "Unduh",
                                        tint = TextSecondary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (inlineChapterQuery.isBlank() && novel.chaptersList.size > inlineChapterLimit) {
                item {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .clickable { inlineChapterLimit += 20 },
                        color = CardDark,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Muat Lebih Banyak Chapter (${novel.chaptersList.size - inlineChapterLimit} lagi)",
                                color = MintSecondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
            if (inlineChapterQuery.isBlank() && NovelRepository.hasMoreChapters(novel.id)) {
                item {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .clickable {
                                scope.launch {
                                    NovelRepository.loadSakuraChaptersIfNeeded(novel.id, loadNextPage = true)
                                }
                            },
                        color = CardDark,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (isLoadingCh) "Memuat..." else "Muat Chapter Berikutnya",
                                color = CyanAccent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }

        // 8. Novel Terkait (Clean Borderless 3-Column Book Covers)
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                SectionHeader(title = "Novel Terkait")
                Spacer(modifier = Modifier.height(12.dp))

                val relatedNovels = remember(novel.id, NovelRepository.novels) {
                    NovelRepository.novels.filter { it.id != novel.id }.take(6)
                }

                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    relatedNovels.chunked(3).forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            rowItems.forEach { itemNovel ->
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable { onNovelClick(itemNovel.id) }
                                ) {
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(145.dp),
                                        shape = RoundedCornerShape(10.dp),
                                        color = CardDark
                                    ) {
                                        NetworkImage(
                                            url = itemNovel.coverUrl,
                                            contentDescription = itemNovel.title,
                                            modifier = Modifier.fillMaxSize(),
                                            contentScale = ContentScale.Crop,
                                            fallbackTitle = itemNovel.title
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = itemNovel.title,
                                        color = TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 2,
                                        lineHeight = 15.sp,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = "${itemNovel.chapters} ch",
                                        color = TextMuted,
                                        fontSize = 10.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 9. Kolom Komentar Pembaca (Borderless Clean Input + Comments)
        item {
            val comments = NovelRepository.commentsByNovel[novel.id].orEmpty()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                SectionHeader(title = "Komentar (${comments.size})")
                Spacer(modifier = Modifier.height(10.dp))

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = CardDark,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        OutlinedTextField(
                            value = commentDraft,
                            onValueChange = { commentDraft = it },
                            placeholder = {
                                Text(
                                    text = "Tulis komentar tentang novel ini...",
                                    color = TextMuted,
                                    fontSize = 12.sp
                                )
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 72.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = InputBg,
                                unfocusedContainerColor = InputBg,
                                focusedTextColor = TextPrimary,
                                unfocusedTextColor = TextPrimary,
                                focusedBorderColor = Color.Transparent,
                                unfocusedBorderColor = Color.Transparent
                            ),
                            shape = RoundedCornerShape(10.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            Button(
                                onClick = {
                                    if (commentDraft.isNotBlank()) {
                                        NovelRepository.addComment(novel.id, commentDraft)
                                        commentDraft = ""
                                        onShowMessage("Komentar terkirim")
                                    }
                                },
                                enabled = commentDraft.isNotBlank(),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MintPrimary,
                                    contentColor = Color.Black,
                                    disabledContainerColor = ButtonDarkBg,
                                    disabledContentColor = TextMuted
                                ),
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 7.dp)
                            ) {
                                Text(
                                    text = "Kirim",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                if (comments.isEmpty()) {
                    Text(
                        text = "Belum ada komentar.",
                        color = TextMuted,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(vertical = 6.dp)
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        comments.forEach { comment ->
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                color = CardDark,
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(30.dp)
                                            .background(Color(comment.avatarColor), CircleShape),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = comment.userName.take(1).uppercase(),
                                            color = Color.White,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 12.sp
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = comment.userName,
                                                color = TextPrimary,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            Text(
                                                text = comment.timestampText,
                                                color = TextMuted,
                                                fontSize = 10.sp
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(3.dp))
                                        Text(
                                            text = comment.content,
                                            color = Color(0xFFD4D4D8),
                                            fontSize = 12.sp,
                                            lineHeight = 17.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(32.dp))
        }
    }

    // All Chapters Dialog
    if (showAllChaptersDialog) {
        var chapterQuery by remember { mutableStateOf("") }
        var chapterLimit by remember { mutableIntStateOf(20) }
        val filteredChapters = remember(novel.chaptersList, chapterQuery) {
            val q = chapterQuery.trim()
            if (q.isBlank()) novel.chaptersList
            else novel.chaptersList.filter {
                it.title.contains(q, ignoreCase = true) ||
                    it.number.toString().contains(q)
            }
        }
        val displayedChapters = remember(filteredChapters, chapterQuery, chapterLimit) {
            if (chapterQuery.isBlank()) filteredChapters.take(chapterLimit)
            else filteredChapters.take(40)
        }
        AlertDialog(
            onDismissRequest = { showAllChaptersDialog = false },
            containerColor = CardDark,
            title = {
                Text(
                    text = "Daftar Chapter (${novel.chaptersList.size} / ${novel.chapters})",
                    color = TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = chapterQuery,
                        onValueChange = { chapterQuery = it },
                        placeholder = {
                            Text(
                                text = "Cari nomor/judul chapter...",
                                color = TextMuted,
                                fontSize = 12.sp
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = "Cari Chapter",
                                tint = TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        trailingIcon = {
                            if (chapterQuery.isNotEmpty()) {
                                IconButton(onClick = { chapterQuery = "" }) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Hapus",
                                        tint = TextMuted,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = InputBg,
                            unfocusedContainerColor = InputBg,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary,
                            focusedBorderColor = MintPrimary,
                            unfocusedBorderColor = Color.Transparent
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 340.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (displayedChapters.isEmpty()) {
                            item {
                                Text(
                                    text = "Chapter tidak ditemukan.",
                                    color = TextMuted,
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(vertical = 12.dp)
                                )
                            }
                        } else {
                            items(displayedChapters, key = { it.number }) { ch ->
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            showAllChaptersDialog = false
                                            onReadChapter(novel.id, ch.number)
                                        },
                                    color = InputBg,
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = ch.title,
                                                color = TextPrimary,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 2
                                            )
                                            Text(
                                                text = ch.readTime,
                                                color = TextMuted,
                                                fontSize = 11.sp
                                            )
                                        }
                                        Icon(
                                            imageVector = LiterateIcons.ChevronRight,
                                            contentDescription = null,
                                            tint = TextMuted,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                        if (chapterQuery.isBlank() && novel.chaptersList.size > chapterLimit) {
                            item {
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { chapterLimit += 20 },
                                    color = ButtonDarkBg,
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 10.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "Muat 20 Chapter Lagi (${novel.chaptersList.size - chapterLimit} tersisa)",
                                            color = MintSecondary,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                        }
                        if (chapterQuery.isBlank() && NovelRepository.hasMoreChapters(novel.id)) {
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
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 10.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = if (NovelRepository.isLoadingChaptersFor(novel.id)) "Memuat..." else "Muat Chapter Berikutnya",
                                            color = MintSecondary,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold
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
                    Text("Tutup", color = MintSecondary)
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
                    text = "Ulasan Pembaca (${novel.reviews.size})",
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
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(text = rev.userName, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                    StarDisplay(rating = rev.stars.toDouble(), starSize = 11.dp)
                                }
                                if (!rev.progressTag.isNullOrBlank()) {
                                    Text(text = rev.progressTag, color = CyanAccent, fontSize = 10.sp)
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = if (hidden) "Spoiler · Ketuk untuk membuka" else rev.content,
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
        Text(text = label, color = TextMuted, fontSize = 13.sp)
        Text(text = value, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}
