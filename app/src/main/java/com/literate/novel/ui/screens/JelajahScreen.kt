package com.literate.novel.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.literate.novel.data.CatalogWindow
import com.literate.novel.data.Novel
import com.literate.novel.data.NovelRepository
import com.literate.novel.ui.components.LiterateIcons
import com.literate.novel.ui.components.NetworkImage
import com.literate.novel.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun JelajahScreen(
    initialGenre: String = "Semua",
    onNovelClick: (String) -> Unit = {}
) {
    var searchQuery by remember { mutableStateOf("") }
    var debouncedQuery by remember { mutableStateOf("") }
    var selectedGenre by remember(initialGenre) { mutableStateOf(initialGenre) }
    var selectedStatus by remember { mutableStateOf("Semua") }
    var showFilters by remember { mutableStateOf(initialGenre != "Semua") }
    var isActionLoading by remember { mutableStateOf(false) }
    var visibleLimit by remember { mutableStateOf(CatalogWindow.PAGE_SIZE) }
    val listState = remember { androidx.compose.foundation.lazy.LazyListState() }
    val scope = rememberCoroutineScope()

    val statusOptions = listOf("Semua", "Ongoing", "Completed")
    val genreOptions = listOf(
        "Semua",
        "Action", "Adventure", "Comedy", "Dark", "Drama",
        "Ecchi", "Fantasy", "Harem", "Historical", "Horror",
        "Isekai", "Josei", "Martial Arts", "Mature", "Mecha",
        "Mystery", "Psychological", "Reincarnation", "Romance",
        "School Life", "Sci-Fi", "Seinen", "Shoujo", "Shounen",
        "Slice of Life", "Sports", "Supernatural", "System",
        "Thriller", "Tragedy", "Wuxia", "Xianxia", "Xuanhuan"
    )

    LaunchedEffect(searchQuery, selectedGenre, selectedStatus) {
        visibleLimit = CatalogWindow.PAGE_SIZE
        val q = searchQuery.trim()
        if (q.length == 1) return@LaunchedEffect
        if (q.isNotBlank()) delay(180) else delay(100)
        debouncedQuery = q
        isActionLoading = true
        try {
            NovelRepository.loadRemoteNovels(
                search = q,
                genre = selectedGenre,
                status = selectedStatus,
                reset = true
            )
        } finally {
            isActionLoading = false
        }
    }

    val aliases = remember(debouncedQuery) {
        com.literate.novel.data.SearchAliasHelper.getCuratedAliases(debouncedQuery)
    }
    val filteredLocal = remember(debouncedQuery, selectedGenre, selectedStatus, NovelRepository.novels.size) {
        NovelRepository.novels.filter { novel ->
            val matchesQuery = debouncedQuery.isBlank() ||
                aliases.any { q ->
                    novel.title.contains(q, ignoreCase = true) ||
                        novel.author.contains(q, ignoreCase = true)
                }
            val matchesGenre = selectedGenre == "Semua" ||
                novel.genres.any { it.equals(selectedGenre, ignoreCase = true) } ||
                novel.genres.isEmpty() || novel.genres == listOf("Novel")
            val matchesStatus = selectedStatus == "Semua" ||
                novel.status.equals(selectedStatus, ignoreCase = true) ||
                novel.status.equals("Unknown", ignoreCase = true)
            matchesQuery && matchesGenre && matchesStatus
        }
    }

    val combinedNovels = remember(filteredLocal, NovelRepository.remoteNovels, debouncedQuery) {
        val seen = HashSet<String>()
        val merged = buildList {
            for (n in filteredLocal) {
                val key = com.literate.novel.data.SearchAliasHelper.normalize(n.title)
                if (key.isNotBlank() && seen.add(key)) add(n)
            }
            for (n in NovelRepository.remoteNovels) {
                val key = com.literate.novel.data.SearchAliasHelper.normalize(n.title)
                if (key.isNotBlank() && seen.add(key)) add(n)
            }
        }
        if (debouncedQuery.isNotBlank()) {
            merged
                .map { n -> n to com.literate.novel.data.SearchAliasHelper.scoreTitleMatch(n.title, aliases) }
                .filter { it.second >= 60 }
                .sortedByDescending { it.second }
                .map { it.first }
        } else {
            merged
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            .padding(horizontal = 16.dp)
    ) {
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "Novel",
            color = TextPrimary,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(14.dp))

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = {
                Text(
                    text = "Cari judul novel atau penulis...",
                    color = TextMuted,
                    fontSize = 13.sp
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = "Cari Novel",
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

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(bottom = 28.dp)
        ) {

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    statusOptions.forEach { st ->
                        val selected = selectedStatus == st
                        Surface(
                            modifier = Modifier.clickable { selectedStatus = st },
                            color = if (selected) MintPrimary else CardDark,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = st,
                                color = if (selected) Color.Black else TextSecondary,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp)
                            )
                        }
                    }

                    val hasActiveFilter = selectedStatus != "Semua" || selectedGenre != "Semua"
                    Surface(
                        modifier = Modifier.clickable { showFilters = !showFilters },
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
                                        modifier = Modifier.clickable {
                                            selectedStatus = "Semua"
                                            selectedGenre = "Semua"
                                        }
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
                                        modifier = Modifier.clickable { selectedStatus = st },
                                        color = if (selected) MintPrimary else ButtonDarkBg,
                                        shape = RoundedCornerShape(6.dp)
                                    ) {
                                        Text(
                                            text = st,
                                            color = if (selected) Color.Black else TextPrimary,
                                            fontSize = 11.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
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
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                genreOptions.forEach { g ->
                                    val selected = selectedGenre == g
                                    Surface(
                                        modifier = Modifier.clickable { selectedGenre = g },
                                        color = if (selected) MintPrimary else ButtonDarkBg,
                                        shape = RoundedCornerShape(6.dp)
                                    ) {
                                        Text(
                                            text = g,
                                            color = if (selected) Color.Black else TextPrimary,
                                            fontSize = 11.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
            }

            if ((isActionLoading || NovelRepository.isLoadingRemote) && combinedNovels.isEmpty()) {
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
            } else if (combinedNovels.isEmpty()) {
                item {
                    Text(
                        text = if (NovelRepository.remoteError) "Gagal memuat katalog. Periksa koneksi lalu coba lagi." else "Novel tidak ditemukan.",
                        color = TextMuted,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 20.dp)
                    )
                }
            } else {
                val rows = combinedNovels.take(visibleLimit).chunked(3)
                items(rows, key = { row -> row.joinToString("|") { it.id } }) { rowItems ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        rowItems.forEach { novel ->
                            NovelGridCard(
                                novel = novel,
                                modifier = Modifier.weight(1f),
                                onClick = { onNovelClick(novel.id) }
                            )
                        }
                        repeat(3 - rowItems.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(8.dp))
                if (NovelRepository.isLoadingRemote && combinedNovels.isNotEmpty() &&
                    CatalogWindow.needsFetch(visibleLimit, combinedNovels.size)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            color = MintPrimary,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                } else if (CatalogWindow.hasMore(
                        visibleLimit, combinedNovels.size,
                        NovelRepository.hasMoreRemote
                    )
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp)
                            .clickable {
                                val needsFetch = CatalogWindow.needsFetch(
                                    visibleLimit, combinedNovels.size
                                )
                                visibleLimit = CatalogWindow.next(visibleLimit, combinedNovels.size)
                                if (needsFetch) scope.launch {
                                    NovelRepository.loadRemoteNovels(
                                        search = searchQuery,
                                        genre = selectedGenre,
                                        status = selectedStatus,
                                        reset = false
                                    )
                                }
                            },
                        color = CardDark,
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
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

@Composable
private fun NovelGridCard(
    novel: Novel,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier.clickable(onClick = onClick)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(152.dp),
            shape = RoundedCornerShape(6.dp),
            color = CardDark
        ) {
            NetworkImage(
                url = novel.coverUrl,
                contentDescription = novel.title,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                fallbackTitle = novel.originalTitle.ifBlank { novel.title }
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = novel.title,
            color = TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 15.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
