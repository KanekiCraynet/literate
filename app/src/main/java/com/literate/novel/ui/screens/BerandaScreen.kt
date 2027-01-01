package com.literate.novel.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import com.literate.novel.data.readingProgressPercentage
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.literate.novel.ui.viewmodel.BerandaViewModel
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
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
            val (greeting, period) = when (hour) {
                in 4..10 -> "Selamat pagi," to "pagi"
                in 11..14 -> "Selamat siang," to "siang"
                in 15..18 -> "Selamat sore," to "sore"
                else -> "Selamat malam," to "malam"
            }
            Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 14.dp)) {
                Text(greeting, color = TextSecondary, fontSize = 13.sp)
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    "Mau baca apa $period ini?",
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
                                    val percentage = novel.readingProgressPercentage()
                                    Text(
                                        text = "${novel.displayChapterNumber(prog?.currentChapter ?: 1)} dari ${novel.chapters} chapter" +
                                            (percentage?.let { " · $it%" } ?: ""),
                                        color = MintSecondary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Spacer(modifier = Modifier.height(7.dp))
                                    if (percentage != null) {
                                        LinearProgressIndicator(
                                            progress = { (percentage / 100f).coerceIn(0.03f, 1f) },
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
                    .heightIn(min = 262.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .border(1.dp, CardBorder, RoundedCornerShape(18.dp))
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

                Surface(
                    color = Color(0xCC0B0E10),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.align(Alignment.TopStart).padding(14.dp)
                ) {
                    Text(
                        text = "✦ NOVEL PILIHAN EDITOR",
                        // Fixed dark badge surface: keep the bright
                        // mint in LIGHT too (theme mint is 3.46:1 here).
                        color = Color(0xFF63E6BE),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomStart)
                        .padding(horizontal = 18.dp, vertical = 16.dp)
                ) {
                    Text(
                        text = spotlightNovel.title,
                        color = TextPrimary,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Serif,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 32.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (spotlightNovel.author.isNotBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "oleh ${spotlightNovel.author}",
                            color = TextSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = listOfNotNull(
                            spotlightNovel.rating.takeIf { it > 0 }?.let { "★ %.1f".format(it) },
                            spotlightNovel.genres.firstOrNull(),
                            "${spotlightNovel.chapters} Bab"
                        ).joinToString("  ·  "),
                        color = TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        HeroButton("Baca Sekarang →", primary = true) {
                            onReadChapter(spotlightNovel.id, spotlightNovel.readingProgress?.currentChapter ?: 1)
                        }
                        HeroButton("Detail", primary = false) { onNovelClick(spotlightNovel.id) }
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
                title = "Populer Minggu Ini",
                trailingText = "Lihat Semua",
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
                role = Role.RadioButton
                this.selected = selected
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
                color = if (selected) OnMintPrimary else TextSecondary,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
            )
        }
      }
    }
}

@Composable
private fun HeroButton(label: String, primary: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .semantics(mergeDescendants = true) { role = Role.Button }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            color = if (primary) MintPrimary else Color(0xCC0B0E10),
            shape = RoundedCornerShape(11.dp),
            border = if (primary) null else androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
        ) {
            Text(
                text = label,
                color = if (primary) OnMintPrimary else Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
            )
        }
    }
}
