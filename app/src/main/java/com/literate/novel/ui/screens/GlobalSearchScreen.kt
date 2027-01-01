package com.literate.novel.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.literate.novel.ui.components.MidnightChip
import com.literate.novel.ui.components.MidnightSearchField
import com.literate.novel.ui.components.NetworkImage
import com.literate.novel.ui.components.SectionHeader
import com.literate.novel.ui.theme.*
import com.literate.novel.ui.viewmodel.GlobalSearchViewModel

@Composable
fun GlobalSearchScreen(
    query: String,
    onQueryChange: (String) -> Unit,
    scopeFilter: String,
    onScopeFilterChange: (String) -> Unit,
    onBackClick: () -> Unit,
    onNovelClick: (String) -> Unit,
    onComicClick: (String) -> Unit
) {
    BackHandler(onBack = onBackClick)

    val viewModel: GlobalSearchViewModel = viewModel()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isSearching = uiState.isSearching
    val novelResults = uiState.novelResults
    val comicResults = uiState.comicResults

    LaunchedEffect(query, scopeFilter) {
        viewModel.onSearchInputChanged(query, scopeFilter)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            .clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
    ) {

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBackClick) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Kembali",
                    tint = TextPrimary
                )
            }
            MidnightSearchField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = "Cari novel, manga, manhwa, webtoon...",
                contentDescription = "Cari",
                modifier = Modifier.weight(1f)
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("Semua", "Novel", "Komik").forEach { tab ->
                MidnightChip(
                    label = tab,
                    selected = scopeFilter == tab,
                    contentDescription = "Cakupan $tab",
                    role = Role.Tab
                ) { onScopeFilterChange(tab) }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        if (isSearching && (novelResults.isNotEmpty() || comicResults.isNotEmpty())) {
            LinearProgressIndicator(
                color = MintPrimary,
                trackColor = CardDark,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
            )
        }

        when {
            query.isBlank() -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Ketik judul novel, manga, manhwa, atau webtoon.\nMendukung singkatan & judul alternatif.",
                        color = TextMuted,
                        fontSize = 13.sp,
                        lineHeight = 19.sp
                    )
                }
            }
            isSearching && novelResults.isEmpty() && comicResults.isEmpty() -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = MintPrimary, strokeWidth = 2.5.dp)
                }
            }
            novelResults.isEmpty() && comicResults.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Tidak ditemukan hasil untuk \"$query\"",
                        color = TextMuted,
                        fontSize = 13.sp
                    )
                }
            }
            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (comicResults.isNotEmpty()) {
                        item {
                            SectionHeader(
                                title = "Komik (${comicResults.size})",
                                modifier = Modifier.padding(vertical = 4.dp)
                            )
                        }
                        itemsIndexed(comicResults, key = { idx, it -> "gc_${it.id}_$idx" }) { _, comic ->
                            GlobalSearchCard(
                                title = comic.title,
                                subtitle = comic.genres.joinToString(" · ").ifBlank { comic.status },
                                badge = "Komik",
                                coverUrl = comic.coverUrl,
                                onClick = { onComicClick(comic.id) }
                            )
                        }
                    }
                    if (novelResults.isNotEmpty()) {
                        item {
                            SectionHeader(
                                title = "Novel (${novelResults.size})",
                                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                            )
                        }
                        itemsIndexed(novelResults, key = { idx, it -> "gn_${it.id}_$idx" }) { _, novel ->
                            GlobalSearchCard(
                                title = novel.title,
                                subtitle = "${novel.author} · ${novel.chapters} Ch",
                                badge = "Novel",
                                coverUrl = novel.coverUrl,
                                fallbackTitle = novel.originalTitle.ifBlank { novel.title },
                                onClick = { onNovelClick(novel.id) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GlobalSearchCard(
    title: String,
    subtitle: String,
    badge: String,
    coverUrl: String,
    fallbackTitle: String = title,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { role = Role.Button }
            .clickable(onClick = onClick),
        color = CardDark,
        shape = RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                modifier = Modifier
                    .width(52.dp)
                    .height(72.dp),
                shape = RoundedCornerShape(10.dp),
                color = CardDarkSecondary
            ) {
                NetworkImage(
                    url = coverUrl,
                    contentDescription = title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    fallbackTitle = fallbackTitle
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = subtitle,
                    color = TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = badge,
                    color = MintSecondary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
