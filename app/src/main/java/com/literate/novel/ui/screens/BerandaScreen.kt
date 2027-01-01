package com.literate.novel.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.literate.novel.data.Novel
import com.literate.novel.data.displayChapterNumber
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.literate.novel.ui.viewmodel.BerandaViewModel
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import com.literate.novel.ui.components.NetworkImage
import com.literate.novel.ui.components.SectionHeader
import com.literate.novel.ui.theme.*

@Composable
fun BerandaScreen(
    onNovelClick: (String) -> Unit = {},
    onReadChapter: (String, Int) -> Unit = { _, _ -> },
    onGenreClick: (String) -> Unit = {},
    onExploreAllClick: () -> Unit = {}
) {
    val viewModel: BerandaViewModel = viewModel()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val featuredNovels = uiState.featuredNovels
    val readingNovels = uiState.readingNovels
    val spotlightNovel = uiState.spotlightNovel
    val catalogNovels = uiState.catalogNovels

    val quickGenres = listOf(
        "Fantasy", "Action", "Isekai", "Romance", "Mystery",
        "Xianxia", "Martial Arts", "Sci-Fi", "Dark", "Comedy",
        "Drama", "Psychological", "School Life", "Supernatural"
    )

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark),
        contentPadding = PaddingValues(bottom = 32.dp)
    ) {
        item {
            val hour = remember { java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) }
            val greeting = when (hour) {
                in 4..10 -> "Selamat pagi,"
                in 11..14 -> "Selamat siang,"
                in 15..18 -> "Selamat sore,"
                else -> "Selamat malam,"
            }
            Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 14.dp)) {
                Text(greeting, color = TextSecondary, fontSize = 13.sp)
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    "Mau baca apa hari ini?",
                    color = TextPrimary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.3).sp
                )
                Spacer(modifier = Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .width(28.dp)
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(MintPrimary)
                )
            }
        }

        if (readingNovels.isNotEmpty()) {
            item {
                Spacer(modifier = Modifier.height(14.dp))
                SectionHeader(
                    title = "Lanjutkan Membaca",
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
                Spacer(modifier = Modifier.height(12.dp))

                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(readingNovels, key = { it.id }) { novel ->
                        val prog = novel.readingProgress
                        Surface(
                            modifier = Modifier
                                .width(288.dp)
                                .semantics(mergeDescendants = true) {
                                    contentDescription = "Lanjutkan membaca ${novel.title}"
                                    role = Role.Button
                                }
                                .clickable {
                                    onReadChapter(novel.id, prog?.currentChapter ?: 1)
                                },
                            color = CardDark,
                            shape = RoundedCornerShape(18.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Surface(
                                    modifier = Modifier.size(width = 52.dp, height = 74.dp),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    NetworkImage(
                                        url = novel.coverUrl,
                                        contentDescription = null,
                                        modifier = Modifier.fillMaxSize().clearAndSetSemantics {},
                                        contentScale = ContentScale.Crop,
                                        fallbackTitle = novel.title
                                    )
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = novel.title,
                                        modifier = Modifier.clearAndSetSemantics {},
                                        color = TextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "${novel.displayChapterNumber(prog?.currentChapter ?: 1)} dari ${novel.chapters} chapter" +
                                            (prog?.let { " · ${it.percentage}%" } ?: ""),
                                        color = MintSecondary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Spacer(modifier = Modifier.height(7.dp))
                                    if (prog != null) {
                                        LinearProgressIndicator(
                                            progress = { (prog.percentage / 100f).coerceIn(0.03f, 1f) },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(3.dp)
                                                .clip(RoundedCornerShape(2.dp)),
                                            color = MintPrimary,
                                            trackColor = ButtonDarkBg
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (spotlightNovel != null) {
        item(key = "hero_${spotlightNovel.id}") {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .heightIn(min = 228.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .semantics {
                        contentDescription = "Buka detail ${spotlightNovel.title}"
                        role = Role.Button
                    }
                    .clickable { onNovelClick(spotlightNovel.id) }
            ) {
                NetworkImage(
                    url = spotlightNovel.coverUrl,
                    contentDescription = null,
                    modifier = Modifier.matchParentSize().clearAndSetSemantics {},
                    contentScale = ContentScale.Crop,
                    showPlaceholderText = false,
                    fallbackTitle = spotlightNovel.title,
                    highRes = true
                )
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color(0x66000000),
                                    Color(0xD9000000),
                                    BgDark
                                )
                            )
                        )
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomStart)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    Surface(
                        modifier = Modifier
                            .width(92.dp)
                            .height(134.dp),
                        shape = RoundedCornerShape(12.dp),
                        shadowElevation = 10.dp
                    ) {
                        NetworkImage(
                            url = spotlightNovel.coverUrl,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize().clearAndSetSemantics {},
                            contentScale = ContentScale.Crop,
                            fallbackTitle = spotlightNovel.title
                        )
                    }

                    Spacer(modifier = Modifier.width(14.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Surface(color = Color(0xCC0B0E10), shape = RoundedCornerShape(8.dp)) {
                            Text(
                                text = "✦ NOVEL PILIHAN EDITOR",
                                color = MintPrimary,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = spotlightNovel.genres.take(3).joinToString(" · "),
                            color = MintSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.6.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = spotlightNovel.title,
                            color = TextPrimary,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Serif,
                            fontSize = 23.sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = 27.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(5.dp))
                        Text(
                            text = spotlightNovel.synopsis,
                            color = TextSecondary,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Surface(
                                modifier = Modifier
                                    .weight(1.6f)
                                    .heightIn(min = 48.dp)
                                    .semantics(mergeDescendants = true) { role = Role.Button }
                                    .clickable {
                                        val ch = spotlightNovel.readingProgress?.currentChapter ?: 1
                                        onReadChapter(spotlightNovel.id, ch)
                                    },
                                color = MintPrimary,
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text(
                                    text = "Baca Sekarang →",
                                    color = Color.Black,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically).padding(horizontal = 8.dp, vertical = 7.dp)
                                )
                            }
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .semantics(mergeDescendants = true) { role = Role.Button }
                                    .clickable { onNovelClick(spotlightNovel.id) },
                                color = ButtonDarkBg,
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text(
                                    text = "Detail",
                                    color = TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    softWrap = false,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically).padding(horizontal = 8.dp, vertical = 7.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
        }

        item {
            Spacer(modifier = Modifier.height(22.dp))
            SectionHeader(
                title = "Jelajahi Genre",
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            Spacer(modifier = Modifier.height(6.dp))
            // One compact horizontal row (concept A), not a FlowRow block:
            // 14 wrapped 48dp chips dominated the first screen. Visual pill
            // is 34dp; the 48dp wrapper keeps the touch target accessible.
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    GenreChip(label = "✦ Semua", selected = true) { onExploreAllClick() }
                }
                items(quickGenres, key = { it }) { genre ->
                    GenreChip(label = genre, selected = false) { onGenreClick(genre) }
                }
            }
        }

        item {
            Spacer(modifier = Modifier.height(24.dp))
            SectionHeader(
                title = "Novel Pilihan",
                trailingText = "Lihat semua",
                onTrailingClick = onExploreAllClick,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            Spacer(modifier = Modifier.height(12.dp))

            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(featuredNovels, key = { it.id }) { novel ->
                    CleanBookPosterItem(
                        novel = novel,
                        modifier = Modifier.width(114.dp),
                        coverHeight = 162.dp,
                        onClick = { onNovelClick(novel.id) }
                    )
                }
            }
        }

        if (catalogNovels.isNotEmpty()) {
            item {
                Spacer(modifier = Modifier.height(26.dp))
                SectionHeader(
                    title = "Koleksi Novel",
                    trailingText = "Lihat semua",
                    onTrailingClick = onExploreAllClick,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
                Spacer(modifier = Modifier.height(12.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    catalogNovels.chunked(3).forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            rowItems.forEach { itemNovel ->
                                CleanBookPosterItem(
                                    novel = itemNovel,
                                    modifier = Modifier.weight(1f),
                                    coverHeight = 148.dp,
                                    onClick = { onNovelClick(itemNovel.id) }
                                )
                            }
                            repeat(3 - rowItems.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CleanBookPosterItem(
    novel: Novel,
    modifier: Modifier = Modifier,
    coverHeight: androidx.compose.ui.unit.Dp,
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
                .height(coverHeight),
            shape = RoundedCornerShape(12.dp),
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
        Spacer(modifier = Modifier.height(7.dp))
        Text(
            text = novel.title,
            modifier = Modifier.clearAndSetSemantics {},
            color = TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 16.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = "${novel.chapters} ch · ${novel.status}",
            color = TextMuted,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun GenreChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = if (selected) "Semua genre" else "Genre $label"
            },
        color = Color.Transparent
    ) {
      Box(modifier = Modifier.height(48.dp), contentAlignment = Alignment.Center) {
        Surface(
            color = if (selected) MintPrimary else CardDark,
            shape = RoundedCornerShape(10.dp),
            border = if (selected) null else androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
        ) {
            Text(
                text = label,
                color = if (selected) Color.Black else TextSecondary,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            )
        }
      }
    }
}
