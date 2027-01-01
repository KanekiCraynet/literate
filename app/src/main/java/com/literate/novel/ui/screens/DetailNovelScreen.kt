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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.literate.novel.data.AgeGate
import com.literate.novel.data.Novel
import com.literate.novel.ui.viewmodel.DetailNovelViewModel
import com.literate.novel.ui.viewmodel.displayedChapters
import com.literate.novel.ui.viewmodel.filterChapters
import com.literate.novel.ui.viewmodel.resumeChapterNumber
import com.literate.novel.ui.components.LiterateIcons
import com.literate.novel.ui.components.NetworkImage
import com.literate.novel.ui.components.SectionHeader
import com.literate.novel.ui.components.StarDisplay
import com.literate.novel.ui.theme.*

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

    // Keyed per novel: AnimatedContent composes the outgoing and
    // incoming Detail screens together during the transition, so a
    // shared ViewModel reset per novel would make the outgoing
    // screen render the incoming novel. See DetailNovelViewModel.
    val viewModel: DetailNovelViewModel = viewModel(
        key = "detail_$novelId",
        factory = viewModelFactory {
            initializer { DetailNovelViewModel(novelId) }
        }
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(novelId) { viewModel.onEntry() }
    DisposableEffect(novelId) {
        onDispose { viewModel.onLeave() }
    }
    LaunchedEffect(uiState.message?.id) {
        uiState.message?.let {
            onShowMessage(it.text)
            viewModel.onMessageShown(it.id)
        }
    }

    val data = uiState.data
    if (data == null) {
        // Unknown id and an empty catalog: show an empty state instead of
        // crashing on novels.first().
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Novel tidak ditemukan")
                Spacer(modifier = Modifier.height(12.dp))
                Button(onClick = onBackClick) { Text("Kembali") }
            }
        }
        return
    }
    val novel = data.novel
    // Derive the lock from the gate itself, not only from the
    // load error: while a chapter load is still in flight the
    // error is not set yet, and after an unlock a retained
    // error is stale. Reading gateVersion recomposes on
    // lock/unlock while this screen stays open. Retained
    // chapters must not be reachable through the read button
    // or the full-list dialog while locked.
    AgeGate.gateVersion
    val gateErrorActive = !AgeGate.isAdult() &&
        (novel.isAdult || AgeGate.isAdultItem(novel.id) ||
            data.chapterLoadError?.contains("18+") == true)
    LaunchedEffect(gateErrorActive) {
        if (gateErrorActive) viewModel.onAllChaptersDialogDismissed()
    }
    val listState = rememberLazyListState()
    LaunchedEffect(novelId) { listState.scrollToItem(0) }
    // Locked (premium/VIP/wait) chapters render as markers in
    // source-number order; they are not in chaptersList, so
    // reader/progress/download never see them.
    val allDisplayChapters = remember(
        novel.chaptersList, novel.lockedChapters
    ) {
        (novel.chaptersList + novel.lockedChapters)
            .sortedBy { it.number }
    }
    val inlineFilteredChapters = remember(
        allDisplayChapters, uiState.inlineChapterQuery
    ) {
        filterChapters(allDisplayChapters, uiState.inlineChapterQuery)
    }
    val inlineDisplayedChapters = remember(
        inlineFilteredChapters,
        uiState.inlineChapterQuery,
        uiState.inlineChapterLimit
    ) {
        displayedChapters(
            inlineFilteredChapters,
            uiState.inlineChapterQuery,
            uiState.inlineChapterLimit
        )
    }
    val isLoadingCh = data.isLoadingChapters

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
    ) {

        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 272.dp)
            ) {
                NetworkImage(
                    url = novel.coverUrl,
                    contentDescription = "Sampul ${novel.title}",
                    modifier = Modifier.matchParentSize(),
                    contentScale = ContentScale.Crop,
                    showPlaceholderText = false,
                    fallbackTitle = novel.originalTitle.ifBlank { novel.title },
                    highRes = true
                )
                Box(
                    modifier = Modifier
                        .matchParentSize()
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

                Surface(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                        .size(48.dp)
                        .clickable(onClick = onBackClick),
                    color = Color(0x88000000),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Kembali",
                            tint = TextPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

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
                        shape = RoundedCornerShape(14.dp),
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
                            fontFamily = FontFamily.Serif,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = 26.sp
                        )

                        Spacer(modifier = Modifier.height(4.dp))

                        Text(
                            text = "${novel.status} · ${novel.chapters} chapter",
                            color = MintSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )

                        Spacer(modifier = Modifier.height(4.dp))

                        @OptIn(ExperimentalLayoutApi::class)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            data.genreLabel.split(" · ").filter { it.isNotBlank() }.forEach { genre ->
                                Surface(
                                    color = CardDark.copy(alpha = 0.85f),
                                    shape = RoundedCornerShape(12.dp),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
                                ) {
                                    Text(
                                        text = genre,
                                        color = TextSecondary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                    )
                                }
                            }
                        }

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

        item {
            val resumeChapterNum = resumeChapterNumber(novel)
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
                    // Gate error active: the reader cannot load this
                    // content, so the primary action must not send a
                    // locked user into it.
                    enabled = !gateErrorActive,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MintPrimary,
                        contentColor = OnMintPrimary
                    ),
                    shape = RoundedCornerShape(14.dp),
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
                        .height(48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CardDarkSecondary,
                        contentColor = TextPrimary
                    ),
                    shape = RoundedCornerShape(14.dp),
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

        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                color = CardDark,
                shape = RoundedCornerShape(18.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row {
                        Text(text = "Status  ", color = TextMuted, fontSize = 12.sp)
                        Text(text = novel.status, color = MintSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Row {
                        Text(text = "Total Bab  ", color = TextMuted, fontSize = 12.sp)
                        Text(text = "${novel.chapters}", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                // Translation starts only once the synopsis item
                // composes, matching the pre-ViewModel effect.
                LaunchedEffect(novel.id, novel.synopsis) {
                    viewModel.onSynopsisVisible()
                }
                SectionHeader(title = "Sinopsis")
                Spacer(modifier = Modifier.height(8.dp))
                val displaySynopsis = uiState.displaySynopsis
                Text(
                    text = displaySynopsis,
                    color = TextSecondary,
                    fontFamily = FontFamily.Serif,
                    fontSize = 15.sp,
                    lineHeight = 23.sp,
                    maxLines = if (uiState.isSynopsisExpanded) Int.MAX_VALUE else 4,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { result ->
                        viewModel.onSynopsisOverflowChange(
                            result.hasVisualOverflow ||
                                result.didOverflowHeight
                        )
                    }
                )
                uiState.synopsisNotice?.let { notice ->
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = notice,
                        color = TextSecondary,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                }
                if (uiState.isSynopsisOverflowing || uiState.isSynopsisExpanded) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (uiState.isSynopsisExpanded) "Tampilkan lebih sedikit" else "Selengkapnya",
                        color = MintPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.clickable { viewModel.onSynopsisExpandedToggle() }
                    )
                }
            }
        }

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
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        DetailRow(label = "Penulis", value = novel.author)
                        HorizontalDivider(color = DividerDark, thickness = 0.5.dp, modifier = Modifier.padding(vertical = 10.dp))
                        DetailRow(label = "Tahun Rilis", value = "${novel.releaseYear}")
                    }
                }
            }
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                SectionHeader(
                    title = if (gateErrorActive) "Daftar Chapter"
                    else "Daftar Chapter (${novel.chaptersList.size})",
                    trailingText = if (!gateErrorActive && novel.chaptersList.size > 20) "Semua" else null,
                    onTrailingClick = { viewModel.onAllChaptersDialogShown() }
                )
                if (novel.chapterNote.isNotBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = novel.chapterNote,
                        color = TextMuted,
                        fontSize = 12.sp
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                if (!gateErrorActive && novel.chaptersList.size > 15) {
                    OutlinedTextField(
                        value = uiState.inlineChapterQuery,
                        onValueChange = { viewModel.onInlineChapterQueryChange(it) },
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
                            if (uiState.inlineChapterQuery.isNotEmpty()) {
                                IconButton(onClick = { viewModel.onInlineChapterQueryChange("") }) {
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
                        shape = RoundedCornerShape(14.dp),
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

        if (gateErrorActive) {
            // Locked: retained chapter rows, downloads, and
            // search stay unreachable even before the load
            // error is set (in-flight) or after it goes stale.
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = data.chapterLoadError
                            ?.takeIf { it.contains("18+") }
                            ?: "Judul ini berating 18+. Verifikasi " +
                            "tanggal lahir di Profil untuk membuka " +
                            "daftar chapter.",
                        color = TextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                }
            }
        } else if (isLoadingCh && novel.chaptersList.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CircularProgressIndicator(color = MintPrimary, strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Memuat daftar chapter dari sumber…",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                }
            }
        } else if (data.chapterLoadError != null &&
            (novel.chaptersList.isEmpty() ||
                data.chapterLoadError.contains("18+"))
        ) {
            // Failed load: say so and offer an in-place retry
            // instead of a silent empty list (24 Dec 2026).
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = data.chapterLoadError,
                        color = TextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    // Gate message: retry deterministically
                    // re-enters the locked gate; only genuine
                    // load failures get the retry button.
                    if (!data.chapterLoadError.contains("18+")) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = { viewModel.onRetryChapters() },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MintPrimary,
                            contentColor = OnMintPrimary
                        ),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(
                            text = "Coba Lagi",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }
                    }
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
                    shape = RoundedCornerShape(14.dp)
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
                val isDl = chapter.number in data.downloadedChapters
                val isDlNow = chapter.number in data.downloadingChapters
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clickable(enabled = !chapter.locked) {
                            onReadChapter(novel.id, chapter.number)
                        },
                    color = CardDark,
                    shape = RoundedCornerShape(14.dp)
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
                                text = when {
                                    chapter.locked ->
                                        chapter.lockedLabel.ifBlank {
                                            "Terkunci di sumber"
                                        }
                                    isDlNow -> "Mengunduh di latar belakang · ketuk ikon untuk batal"
                                    isDl -> "Tersimpan offline · ${chapter.readTime}"
                                    else -> chapter.readTime
                                },
                                color = when {
                                    chapter.locked -> TextSecondary
                                    isDl || isDlNow -> MintPrimary
                                    else -> TextMuted
                                },
                                fontSize = 11.sp
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            modifier = Modifier
                                .size(32.dp)
                                .clickable(enabled = !chapter.locked) {
                                    viewModel.onDownloadChapter(chapter)
                                },
                            color = if (isDl) MintPrimary.copy(alpha = 0.16f) else InputBg,
                            shape = RoundedCornerShape(12.dp)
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
            if (uiState.inlineChapterQuery.isBlank() && novel.chaptersList.size > uiState.inlineChapterLimit) {
                item {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .clickable { viewModel.onInlineChapterLimitIncrease() },
                        color = CardDark,
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Muat Lebih Banyak Chapter (${novel.chaptersList.size - uiState.inlineChapterLimit} lagi)",
                                color = MintSecondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
            if (uiState.inlineChapterQuery.isBlank() && data.hasMoreChapters) {
                item {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .clickable { viewModel.onLoadNextChapterPage() },
                        color = CardDark,
                        shape = RoundedCornerShape(14.dp)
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

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                SectionHeader(title = "Novel Terkait")
                Spacer(modifier = Modifier.height(12.dp))

                val relatedNovels = data.relatedNovels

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
                                        shape = RoundedCornerShape(14.dp),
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

        item {
            Spacer(modifier = Modifier.height(32.dp))
        }
    }

    if (uiState.showAllChaptersDialog && !gateErrorActive) {
        val chapterQuery = uiState.dialogChapterQuery
        val chapterLimit = uiState.dialogChapterLimit
        val filteredChapters = remember(allDisplayChapters, chapterQuery) {
            filterChapters(allDisplayChapters, chapterQuery)
        }
        val displayedChapters = remember(
            filteredChapters, chapterQuery, chapterLimit
        ) {
            displayedChapters(filteredChapters, chapterQuery, chapterLimit)
        }
        AlertDialog(
            onDismissRequest = { viewModel.onAllChaptersDialogDismissed() },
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
                        onValueChange = { viewModel.onDialogChapterQueryChange(it) },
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
                                IconButton(onClick = { viewModel.onDialogChapterQueryChange("") }) {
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
                        shape = RoundedCornerShape(14.dp),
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
                                        .clickable(enabled = !ch.locked) {
                                            viewModel.onAllChaptersDialogDismissed()
                                            onReadChapter(novel.id, ch.number)
                                        },
                                    color = InputBg,
                                    shape = RoundedCornerShape(14.dp)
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
                                                text = if (ch.locked) {
                                                    ch.lockedLabel.ifBlank {
                                                        "Terkunci di sumber"
                                                    }
                                                } else ch.readTime,
                                                color = if (ch.locked) {
                                                    TextSecondary
                                                } else TextMuted,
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
                                        .clickable { viewModel.onDialogChapterLimitIncrease() },
                                    color = ButtonDarkBg,
                                    shape = RoundedCornerShape(14.dp)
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
                        if (chapterQuery.isBlank() && data.hasMoreChapters) {
                            item {
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { viewModel.onLoadNextChapterPage() },
                                    color = ButtonDarkBg,
                                    shape = RoundedCornerShape(14.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 10.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = if (data.isLoadingChapters) "Memuat..." else "Muat Chapter Berikutnya",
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
                TextButton(onClick = { viewModel.onAllChaptersDialogDismissed() }) {
                    Text("Tutup", color = MintSecondary)
                }
            }
        )
    }

    if (uiState.showAllReviewsDialog) {
        AlertDialog(
            onDismissRequest = { viewModel.onAllReviewsDialogDismissed() },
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
                        val hidden = rev.isSpoiler && rev.id !in uiState.revealedSpoilers
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.onReviewClick(rev.id, rev.isSpoiler)
                                },
                            color = InputBg,
                            shape = RoundedCornerShape(14.dp)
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
                    viewModel.onAllReviewsDialogDismissed()
                    onRateNowClick(novel)
                }) {
                    Text("Tulis Ulasan", color = MintPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.onAllReviewsDialogDismissed() }) {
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
