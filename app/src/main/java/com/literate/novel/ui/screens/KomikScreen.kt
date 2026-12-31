package com.literate.novel.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.literate.novel.data.CatalogWindow
import com.literate.novel.data.ComicItem
import com.literate.novel.data.ComicType
import com.literate.novel.data.DownloadManager
import com.literate.novel.ui.components.LiterateIcons
import com.literate.novel.ui.components.NetworkImage
import com.literate.novel.ui.components.SectionHeader
import com.literate.novel.ui.theme.*
import com.literate.novel.ui.viewmodel.DetailKomikViewModel
import com.literate.novel.ui.viewmodel.KomikViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KomikScreen(
    onComicClick: (String) -> Unit = {}
) {
    val viewModel: KomikViewModel = viewModel()
    val catalogWindow = remember { CatalogWindow() }
    // The ViewModel outlives this composition; entry re-checks
    // the catalog (repository TTL decides reuse).
    LaunchedEffect(Unit) { viewModel.onScreenEntry() }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val searchQuery = uiState.searchQuery
    val selectedType = uiState.selectedType
    val selectedStatus = uiState.selectedStatus
    val selectedGenre = uiState.selectedGenre
    val showFilters = uiState.showFilters
    val isActionLoading = uiState.isActionLoading
    val isRefreshing = uiState.isRefreshing
    val allComics = uiState.catalog.comics
    val displayedComics = allComics.take(uiState.visibleLimit)
    val listState = rememberLazyListState()

    val statusOptions = listOf("Semua", "Ongoing", "Completed")
    val genreOptions = listOf(
        "Semua",
        "Action", "Adventure", "Comedy", "Dark", "Drama",
        "Ecchi", "Fantasy", "Harem", "Historical", "Horror",
        "Isekai", "Josei", "Martial Arts", "Mature", "Mecha",
        "Mystery", "Psychological", "Reincarnation", "Romance",
        "School Life", "Sci-Fi", "Seinen", "Shoujo", "Shounen",
        "Slice of Life", "Sports", "Supernatural", "System",
        "Thriller", "Tragedy", "Wuxia", "Xianxia"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            .padding(horizontal = 16.dp)
    ) {
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "Komik",
            color = TextPrimary,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(14.dp))

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { viewModel.onSearchQueryChange(it) },
            placeholder = {
                Text(
                    text = "Cari manga, manhwa, atau webtoon...",
                    color = TextMuted,
                    fontSize = 13.sp
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = "Cari Komik",
                    tint = TextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            },
            modifier = Modifier.fillMaxWidth(),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = CardDark,
                unfocusedContainerColor = CardDark,
                focusedTextColor = TextPrimary,
                unfocusedTextColor = TextPrimary,
                focusedBorderColor = Color.Transparent,
                unfocusedBorderColor = Color.Transparent
            ),
            shape = RoundedCornerShape(8.dp),
            singleLine = true
        )
        Spacer(modifier = Modifier.height(10.dp))

        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = { viewModel.onRefresh() },
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 28.dp)
        ) {

        item {
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val options: List<Pair<ComicType?, String>> = listOf(
                    null to "Semua",
                    ComicType.MANGA to "Manga",
                    ComicType.MANHWA to "Manhwa",
                    ComicType.WEBTOON to "Webtoon"
                )
                options.forEach { (typeVal, label) ->
                    val selected = selectedType == typeVal
                    Surface(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .semantics(mergeDescendants = true) {
                                contentDescription = "Tipe $label"
                                role = Role.RadioButton
                                this.selected = selected
                            }
                            .clickable {
                            viewModel.onTypeSelected(typeVal)
                        },
                        color = if (selected) MintPrimary else CardDark,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = label,
                            color = if (selected) Color.Black else TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            modifier = Modifier.heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically).padding(horizontal = 13.dp, vertical = 7.dp)
                        )
                    }
                }

                val hasActiveFilter = selectedStatus != "Semua" || selectedGenre != "Semua"
                Surface(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics(mergeDescendants = true) {
                            contentDescription = "Filter"
                            role = Role.Button
                        }
                        .clickable { viewModel.onFiltersToggle() },
                    color = if (hasActiveFilter || showFilters) MintSecondary.copy(alpha = 0.2f) else CardDark,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = LiterateIcons.Tune,
                            contentDescription = "Filter",
                            tint = if (hasActiveFilter || showFilters) MintPrimary else TextSecondary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = buildString {
                                append("Filter")
                                if (hasActiveFilter) {
                                    val parts = listOfNotNull(
                                        selectedStatus.takeIf { it != "Semua" },
                                        selectedGenre.takeIf { it != "Semua" }
                                    )
                                    append(" (${parts.joinToString(" · ")})")
                                }
                            },
                            color = if (hasActiveFilter || showFilters) MintPrimary else TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            if (showFilters) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = CardDark,
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Status",
                                color = TextSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (selectedStatus != "Semua" || selectedGenre != "Semua") {
                                Text(
                                    text = "Reset",
                                    color = MintSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.heightIn(min = 48.dp).semantics(mergeDescendants = true) { role = Role.Button }.clickable { viewModel.onFiltersReset() }.wrapContentHeight(Alignment.CenterVertically)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            statusOptions.forEach { st ->
                                val selected = selectedStatus == st
                                Surface(
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .semantics(mergeDescendants = true) {
                                            contentDescription = "Status $st"
                                            role = Role.RadioButton
                                            this.selected = selected
                                        }
                                        .clickable { viewModel.onStatusSelected(st) },
                                    color = if (selected) MintPrimary else ButtonDarkBg,
                                    shape = RoundedCornerShape(6.dp)
                                ) {
                                    Text(
                                        text = st,
                                        color = if (selected) Color.Black else TextPrimary,
                                        fontSize = 11.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        modifier = Modifier.heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically).padding(horizontal = 12.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "Genre",
                            color = TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        @OptIn(ExperimentalLayoutApi::class)
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            genreOptions.forEach { g ->
                                val selected = selectedGenre == g
                                Surface(
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .semantics(mergeDescendants = true) {
                                            contentDescription = "Genre $g"
                                            role = Role.RadioButton
                                            this.selected = selected
                                        }
                                        .clickable { viewModel.onGenreSelected(g) },
                                    color = if (selected) MintPrimary else ButtonDarkBg,
                                    shape = RoundedCornerShape(6.dp)
                                ) {
                                    Text(
                                        text = g,
                                        color = if (selected) Color.Black else TextPrimary,
                                        fontSize = 11.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        modifier = Modifier.heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically).padding(horizontal = 12.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
        }

        // Cached rows stay visible while the network revalidates; the
        // spinner is only for a load with nothing to show yet.
        if ((isActionLoading || uiState.catalog.isLoadingCatalog) && allComics.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        color = MintPrimary,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }
        } else if (allComics.isEmpty()) {
            item {
                Text(
                    text = "Komik tidak ditemukan.",
                    color = TextMuted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 20.dp)
                )
            }
        } else {
            val rows = displayedComics.chunked(3)
            items(rows, key = { row -> row.joinToString("|") { it.id } }) { rowItems ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    rowItems.forEach { comic ->
                        ComicGridCard(
                            comic = comic,
                            modifier = Modifier.weight(1f),
                            onClick = { onComicClick(comic.id) }
                        )
                    }
                    repeat(3 - rowItems.size) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }

            if (catalogWindow.hasMore(
                    uiState.visibleLimit,
                    allComics.size,
                    uiState.catalog.hasMoreCatalog
                ) &&
                !uiState.catalog.isLoadingCatalog && !isActionLoading
            ) {
                item {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.onLoadMore() },
                        color = CardDark,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (uiState.catalog.isLoadingMore) {
                                CircularProgressIndicator(
                                    color = MintPrimary,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp)
                                )
                            } else {
                                Text(
                                    text = "Muat lagi",
                                    color = MintSecondary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }
        }
        }
        }
    }
}

@Composable
private fun ComicGridCard(
    comic: ComicItem,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = comic.title
                role = Role.Button
            }
            .clickable(onClick = onClick)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(152.dp),
            shape = RoundedCornerShape(6.dp),
            color = CardDark
        ) {
            NetworkImage(
                url = comic.coverUrl,
                contentDescription = null,
                // Card semantics announce the title once;
                // cover/placeholder must not repeat it.
                modifier = Modifier.fillMaxSize().clearAndSetSemantics {},
                contentScale = ContentScale.Crop,
                fallbackTitle = comic.title
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = comic.title,
            modifier = Modifier.clearAndSetSemantics {},
            color = TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 15.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun ComicDetailScreen(
    comicId: String,
    onBackClick: () -> Unit,
    onReadChapter: (String, Int) -> Unit,
    onBookmarkClick: (ComicItem) -> Unit = {},
    onShowMessage: (String) -> Unit = {}
) {
    BackHandler(onBack = onBackClick)
    val viewModel: DetailKomikViewModel = viewModel()

    // Read before the not-found early return: an adult detail
    // opened while locked returns null from getComicById, and
    // without this read the locked page never observes the
    // unlock, so it stays not-found after the gate opens.
    val gateVersion = com.literate.novel.data.AgeGate.gateVersion
    LaunchedEffect(comicId, gateVersion) {
        viewModel.loadDetailIfNeeded(comicId)
    }

    val scope = rememberCoroutineScope()
    // Never fall back to another comic: an unknown id (empty catalog,
    // stale deep link) shows a not-found state instead of crashing on
    // comics.first() or rendering the wrong title.
    val comic = viewModel.getComicById(comicId)
    if (comic == null) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(BgDark)
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = "Komik tidak ditemukan.",
                color = TextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = viewModel.detailError(comicId)
                    ?: "Katalog belum termuat atau komik sudah tidak tersedia.",
                color = TextMuted,
                fontSize = 13.sp
            )
            Spacer(modifier = Modifier.height(16.dp))
            Button(onClick = {
                scope.launch {
                    viewModel.retryLoad(comicId)
                }
            }) {
                Text("Coba Lagi")
            }
            Spacer(modifier = Modifier.height(8.dp))
            TextButton(onClick = onBackClick) {
                Text("Kembali")
            }
        }
        return
    }
    val savedProgress = remember(comicId, comic.chapters.size) {
        viewModel.loadComicScrollPosition(comicId)
    }
    val resumeChapter = savedProgress?.chapterNumber
        ?.takeIf { num -> comic.chapters.any { it.number == num } }
        ?: comic.chapters.firstOrNull()?.number
        ?: 1


    val isLoading = viewModel.isLoadingDetail(comicId)
    var chapterQuery by remember(comicId) { mutableStateOf("") }
    var chapterLimit by remember(comicId) { mutableStateOf(20) }
    val displayedChapters = remember(comic.chapters, chapterQuery, chapterLimit) {
        val q = chapterQuery.trim()
        if (q.isNotBlank()) {
            comic.chapters.filter {
                it.title.contains(q, ignoreCase = true) || it.number.toString() == q
            }.take(20)
        } else {
            comic.chapters.take(chapterLimit)
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark),
        contentPadding = PaddingValues(bottom = 32.dp)
    ) {

        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(270.dp)
            ) {
                NetworkImage(
                    url = comic.coverUrl,
                    contentDescription = "Sampul ${comic.title}",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    showPlaceholderText = false,
                    fallbackTitle = comic.title,
                    highRes = true
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color(0x55000000), Color(0xCC000000), BgDark)
                            )
                        )
                )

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
                            url = comic.coverUrl,
                            contentDescription = comic.title,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                            fallbackTitle = comic.title
                        )
                    }

                    Spacer(modifier = Modifier.width(14.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = comic.title,
                            color = TextPrimary,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = 23.sp
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "${comic.status} · ${comic.chapters.size} chapter",
                            color = CyanAccent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = comic.genres.map { viewModel.normalizeGenreLabel(it) }.filter { it.isNotBlank() }.distinct().joinToString(" · "),
                            color = TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }

        item {
            val currentShelf = viewModel.getComicBookshelf(comic.id)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { onReadChapter(comic.id, resumeChapter) },
                    enabled = comic.chapters.isNotEmpty(),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MintPrimary,
                        contentColor = Color.Black,
                        disabledContainerColor = ButtonDarkBg,
                        disabledContentColor = TextMuted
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
                        text = when {
                            isLoading -> "Memuat..."
                            savedProgress != null -> "Lanjut Baca · Ch. $resumeChapter"
                            else -> "Mulai Baca · Ch. $resumeChapter"
                        },
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Button(
                    onClick = { onBookmarkClick(comic) },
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
                        imageVector = if (currentShelf != null) LiterateIcons.Bookmark else LiterateIcons.BookmarkBorder,
                        contentDescription = null,
                        tint = if (currentShelf != null) MintPrimary else TextPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (currentShelf != null) "Disimpan" else "Simpan",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        if (comic.synopsis.isNotBlank()) {
            item {
                var isComicSynopsisExpanded by remember(comic.id) { mutableStateOf(false) }
                var isComicSynopsisOverflowing by remember(comic.id) { mutableStateOf(false) }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    SectionHeader(title = "Sinopsis")
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = comic.synopsis,
                        color = Color(0xFFD4D4D8),
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        maxLines = if (isComicSynopsisExpanded) Int.MAX_VALUE else 4,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { result ->
                            if (!isComicSynopsisExpanded) {
                                isComicSynopsisOverflowing = result.hasVisualOverflow || result.didOverflowHeight
                            }
                        }
                    )
                    if (isComicSynopsisOverflowing || isComicSynopsisExpanded) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = if (isComicSynopsisExpanded) "Tampilkan lebih sedikit" else "Selengkapnya",
                            color = MintSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.clickable { isComicSynopsisExpanded = !isComicSynopsisExpanded }
                        )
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
                SectionHeader(title = "Daftar Chapter (${comic.chapters.size})")
                Spacer(modifier = Modifier.height(10.dp))
                if (comic.chapters.size > 15) {
                    OutlinedTextField(
                        value = chapterQuery,
                        onValueChange = { chapterQuery = it },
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

        if (isLoading && comic.chapters.isEmpty()) {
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
        } else if (comic.chapters.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = viewModel.detailError(comicId)
                            ?: "Chapter belum tersedia dari sumber.",
                        color = TextMuted,
                        fontSize = 13.sp
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(onClick = {
                        scope.launch { viewModel.loadDetailIfNeeded(comicId) }
                    }) {
                        Text("Coba Lagi")
                    }
                }
            }
        } else {
            items(displayedChapters, key = { it.path }) { ch ->
                val isDownloaded = DownloadManager.isComicChapterDownloaded(comic.id, ch.path)
                val isDownloading = DownloadManager.isComicChapterDownloading(comic.id, ch.path)

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clickable { onReadChapter(comic.id, ch.number) },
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
                                text = ch.title,
                                color = TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (isDownloaded) {
                                Text(
                                    text = "Tersimpan offline",
                                    color = MintPrimary,
                                    fontSize = 10.sp
                                )
                            } else if (isDownloading) {
                                val progress = DownloadManager
                                    .downloadProgress[
                                        DownloadManager.comicWorkKey(
                                            comic.id, ch.path
                                        )
                                    ] ?: -1f
                                Text(
                                    text = if (progress >= 0f) {
                                        "Mengunduh ${(progress * 100).toInt()}% · ketuk untuk batal"
                                    } else {
                                        "Mengunduh di latar belakang · ketuk untuk batal"
                                    },
                                    color = MintPrimary,
                                    fontSize = 10.sp
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(8.dp))

                        Surface(
                            modifier = Modifier
                                .size(32.dp)
                                .clickable {
                                    if (isDownloading) {
                                        DownloadManager.cancelComicDownload(
                                            comic.id, ch.path
                                        )
                                        onShowMessage(
                                            "Download ${ch.title} dibatalkan"
                                        )
                                    } else if (!isDownloaded) {
                                        scope.launch {
                                            val ok = DownloadManager.downloadComicChapter(comic.id, ch)
                                            onShowMessage(
                                                if (ok) "Download ${ch.title} dimulai di latar belakang"
                                                else "Gagal memulai download ${ch.title}"
                                            )
                                        }
                                    }
                                },
                            color = if (isDownloaded) MintPrimary.copy(alpha = 0.16f) else InputBg,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                when {
                                    isDownloading -> CircularProgressIndicator(
                                        color = MintPrimary,
                                        strokeWidth = 1.5.dp,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    isDownloaded -> Icon(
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
            if (chapterQuery.isBlank() && comic.chapters.size > chapterLimit) {
                item {
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .clickable { chapterLimit += 20 },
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
                                text = "Muat Lebih Banyak Chapter (${comic.chapters.size - chapterLimit} lagi)",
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
}
