package com.literate.novel.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.literate.novel.data.CatalogWindow
import com.literate.novel.data.Novel
import com.literate.novel.ui.components.LiterateIcons
import com.literate.novel.ui.components.NetworkImage
import com.literate.novel.ui.theme.*
import com.literate.novel.ui.viewmodel.JelajahViewModel

@Composable
fun JelajahScreen(
    initialGenre: String = "Semua",
    onNovelClick: (String) -> Unit = {}
) {
    val viewModel: JelajahViewModel = viewModel()
    val catalogWindow = remember { CatalogWindow() }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val searchQuery = uiState.searchQuery
    val selectedGenre = uiState.selectedGenre
    val selectedStatus = uiState.selectedStatus
    val showFilters = uiState.showFilters
    val isActionLoading = uiState.isActionLoading
    val visibleLimit = uiState.visibleLimit
    val combinedNovels = uiState.combinedNovels
    val listState = remember { androidx.compose.foundation.lazy.LazyListState() }

    LaunchedEffect(initialGenre) { viewModel.onInitialGenre(initialGenre) }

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
            onValueChange = { viewModel.onSearchQueryChange(it) },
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
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    statusOptions.forEach { st ->
                        val selected = selectedStatus == st
                        Surface(
                            modifier = Modifier.heightIn(min = 48.dp).semantics(mergeDescendants = true) { contentDescription = "Status $st"; role = Role.RadioButton; this.selected = selectedStatus == st }.clickable { viewModel.onStatusSelected(st) },
                            color = if (selected) MintPrimary else CardDark,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = st,
                                color = if (selected) Color.Black else TextSecondary,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                modifier = Modifier.heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically).padding(horizontal = 13.dp, vertical = 7.dp)
                            )
                        }
                    }

                    val hasActiveFilter = selectedStatus != "Semua" || selectedGenre != "Semua"
                    Surface(
                        modifier = Modifier.heightIn(min = 48.dp).semantics(mergeDescendants = true) { role = Role.Button; stateDescription = if (showFilters) "Terbuka" else "Tertutup" }.clickable { viewModel.onFiltersToggle() },
                        color = if (hasActiveFilter || showFilters) MintSecondary.copy(alpha = 0.2f) else CardDark,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically).padding(horizontal = 12.dp, vertical = 7.dp),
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
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .semantics(mergeDescendants = true) { role = Role.Button }
                                            .clickable { viewModel.onFiltersReset() }
                                            .wrapContentHeight(Alignment.CenterVertically)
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
                                        modifier = Modifier.heightIn(min = 48.dp).semantics(mergeDescendants = true) { contentDescription = "Status $st"; role = Role.RadioButton; this.selected = selectedStatus == st }.clickable { viewModel.onStatusSelected(st) },
                                        color = if (selected) MintPrimary else ButtonDarkBg,
                                        shape = RoundedCornerShape(6.dp)
                                    ) {
                                        Text(
                                            text = st,
                                            color = if (selected) Color.Black else TextPrimary,
                                            fontSize = 11.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            modifier = Modifier.heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically).padding(horizontal = 12.dp, vertical = 7.dp)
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
                                        modifier = Modifier.heightIn(min = 48.dp).semantics(mergeDescendants = true) { contentDescription = "Genre $g"; role = Role.RadioButton; this.selected = selectedGenre == g }.clickable { viewModel.onGenreSelected(g) },
                                        color = if (selected) MintPrimary else ButtonDarkBg,
                                        shape = RoundedCornerShape(6.dp)
                                    ) {
                                        Text(
                                            text = g,
                                            color = if (selected) Color.Black else TextPrimary,
                                            fontSize = 11.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            modifier = Modifier.heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically).padding(horizontal = 12.dp, vertical = 7.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
            }

            if ((isActionLoading || uiState.catalog.isLoadingRemote) && combinedNovels.isEmpty()) {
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
                        text = if (uiState.catalog.remoteError) "Gagal memuat katalog. Periksa koneksi lalu coba lagi." else "Novel tidak ditemukan.",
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
                if (uiState.catalog.isLoadingRemote && combinedNovels.isNotEmpty() &&
                    catalogWindow.needsFetch(visibleLimit, combinedNovels.size)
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
                } else if (catalogWindow.hasMore(
                        visibleLimit, combinedNovels.size,
                        uiState.catalog.hasMoreRemote
                    )
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp)
                            .heightIn(min = 48.dp)
                            .semantics(mergeDescendants = true) { role = Role.Button }
                            .clickable { viewModel.onLoadMoreClick() },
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
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = novel.title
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
                url = novel.coverUrl,
                contentDescription = null,
                // Card semantics announce the title once;
                // cover/placeholder must not repeat it.
                modifier = Modifier.fillMaxSize().clearAndSetSemantics {},
                contentScale = ContentScale.Crop,
                fallbackTitle = novel.originalTitle.ifBlank { novel.title }
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = novel.title,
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
