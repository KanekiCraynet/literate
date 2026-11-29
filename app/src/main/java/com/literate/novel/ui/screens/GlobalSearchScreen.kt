package com.literate.novel.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.literate.novel.data.*
import com.literate.novel.ui.components.NetworkImage
import com.literate.novel.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private object GlobalSearchMemoryCache {
    private const val MAX_ENTRIES = 40
    val novels = object : LinkedHashMap<String, List<Novel>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Novel>>?): Boolean = size > MAX_ENTRIES
    }
    val comics = object : LinkedHashMap<String, List<ComicItem>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<ComicItem>>?): Boolean = size > MAX_ENTRIES
    }
}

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

    var isSearching by remember { mutableStateOf(false) }
    var novelResults by remember { mutableStateOf<List<Novel>>(emptyList()) }
    var comicResults by remember { mutableStateOf<List<ComicItem>>(emptyList()) }

    LaunchedEffect(query, scopeFilter) {
        val q = query.trim()
        if (q.length < 2) {
            novelResults = emptyList()
            comicResults = emptyList()
            isSearching = false
            return@LaunchedEffect
        }

        val includeNovels = scopeFilter == "Semua" || scopeFilter == "Novel"
        val includeComics = scopeFilter == "Semua" || scopeFilter == "Komik"
        val aliases = SearchAliasHelper.getCuratedAliases(q)
        val remoteQuery = aliases.firstOrNull() ?: q
        val cacheKey = SearchAliasHelper.normalize(remoteQuery)

        // 1. Instant 0ms local + cached results (no delay, no stutter!)
        val cachedNovels = if (includeNovels) GlobalSearchMemoryCache.novels[cacheKey] else emptyList()
        val cachedComics = if (includeComics) GlobalSearchMemoryCache.comics[cacheKey] else emptyList()

        val instantLocalNovels = if (includeNovels) {
            withContext(Dispatchers.Default) {
                val pool = (NovelRepository.novels + NovelRepository.remoteNovels).distinctBy { it.id }
                val seenTitles = HashSet<String>()
                pool.mapNotNull { n ->
                    val s = maxOf(
                        SearchAliasHelper.scoreTitleMatch(n.title, aliases),
                        if (aliases.any { a -> n.author.contains(a, ignoreCase = true) }) 120 else 0
                    )
                    if (s >= 60) n to s else null
                }
                    .sortedByDescending { it.second }
                    .map { it.first }
                    .filter { seenTitles.add(SearchAliasHelper.normalize(it.title)) }
                    .take(8)
            }
        } else emptyList()

        if (cachedNovels != null) {
            novelResults = cachedNovels
        } else {
            novelResults = instantLocalNovels
        }
        if (cachedComics != null) {
            comicResults = cachedComics
        } else if (!includeComics) {
            comicResults = emptyList()
        }

        if (cachedNovels != null && cachedComics != null) {
            isSearching = false
            return@LaunchedEffect
        }

        // Tiny debounce only for remote network requests while typing fast
        delay(80)
        isSearching = true
        try {
            coroutineScope {
                if (includeNovels && cachedNovels == null) {
                    launch {
                        withTimeoutOrNull(1800L) {
                            NovelRepository.loadRemoteNovels(
                                search = remoteQuery,
                                genre = "Semua",
                                status = "Semua",
                                reset = true
                            )
                        }
                        val merged = withContext(Dispatchers.Default) {
                            val seen = HashSet<String>()
                            val seenIds = HashSet<String>()
                            (instantLocalNovels + NovelRepository.remoteNovels)
                                .asSequence()
                                .map { n -> n to SearchAliasHelper.scoreTitleMatch(n.title, aliases) }
                                .filter { it.second >= 60 }
                                .sortedWith(
                                    compareByDescending<Pair<com.literate.novel.data.Novel, Int>> { it.second }
                                        .thenByDescending { it.first.chapters }
                                )
                                .map { it.first }
                                .filter {
                                    val k = SearchAliasHelper.canonicalGroupKey(it.title).ifBlank { SearchAliasHelper.normalize(it.title) }
                                    k.isNotBlank() && seenIds.add(it.id) && seen.add(k)
                                }
                                .take(8)
                                .toList()
                        }
                        GlobalSearchMemoryCache.novels[cacheKey] = merged
                        novelResults = merged
                    }
                }
                if (includeComics && cachedComics == null) {
                    launch {
                        val limit = if (remoteQuery.contains("umineko", ignoreCase = true)) 12 else 6
                        val comics = withTimeoutOrNull(3200L) {
                            ComicRepository.searchComicsRanked(remoteQuery, typeFilter = null).take(limit)
                        }.orEmpty().distinctBy { it.id }
                        GlobalSearchMemoryCache.comics[cacheKey] = comics
                        comicResults = comics
                    }
                }
            }
        } finally {
            isSearching = false
        }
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
        // Search Header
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
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = {
                    Text(
                        "Cari novel, manga, manhwa, webtoon...",
                        color = TextMuted,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = {
                    Icon(Icons.Default.Search, contentDescription = null, tint = MintPrimary, modifier = Modifier.size(20.dp))
                },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { onQueryChange("") }) {
                            Icon(Icons.Default.Close, contentDescription = "Hapus", tint = TextMuted, modifier = Modifier.size(18.dp))
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(10.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = InputBg,
                    unfocusedContainerColor = InputBg,
                    focusedBorderColor = MintPrimary,
                    unfocusedBorderColor = Color.Transparent,
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary,
                    cursorColor = MintPrimary
                ),
                modifier = Modifier.weight(1f)
            )
        }

        // Scope Filter Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("Semua", "Novel", "Komik").forEach { tab ->
                val selected = scopeFilter == tab
                Surface(
                    modifier = Modifier.clickable { onScopeFilterChange(tab) },
                    color = if (selected) MintPrimary else CardDark,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = tab,
                        color = if (selected) Color.Black else TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                    )
                }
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
                            Text(
                                text = "Komik (${comicResults.size})",
                                color = MintPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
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
                            Text(
                                text = "Novel (${novelResults.size})",
                                color = CyanAccent,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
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
            .clickable(onClick = onClick),
        color = CardDark,
        shape = RoundedCornerShape(8.dp)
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
                shape = RoundedCornerShape(6.dp),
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
