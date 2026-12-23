package com.literate.novel.ui.screens

import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.literate.novel.data.ComicItem
import com.literate.novel.data.GuestStorage
import com.literate.novel.data.Novel
import com.literate.novel.data.displayChapterNumber
import com.literate.novel.ui.components.CollectionGridItem
import com.literate.novel.ui.components.LiterateIcons
import com.literate.novel.ui.components.ManageCollectionToolbar
import com.literate.novel.ui.components.ManageableCollectionGrid
import com.literate.novel.ui.components.NetworkImage
import com.literate.novel.ui.components.RatingPill
import com.literate.novel.ui.components.SectionHeader
import com.literate.novel.ui.theme.*
import com.literate.novel.ui.viewmodel.PerpustakaanViewModel

@Composable
fun PerpustakaanScreen(
    isActiveTab: Boolean = true,
    onNovelClick: (String) -> Unit = {},
    onReadChapter: (String, Int) -> Unit = { _, _ -> },
    onReviewClick: (Novel) -> Unit = {},
    onBookmarkClick: (Novel) -> Unit = {},
    onManageSavedClick: () -> Unit = {},
    onComicClick: (String) -> Unit = {},
    onReadComicChapter: (String, Int, Boolean) -> Unit = { _, _, _ -> }
) {
    val viewModel: PerpustakaanViewModel = viewModel()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val selectedFilterIndex = uiState.selectedFilterIndex
    val isManagingSaved = uiState.isManagingSaved
    val selectedSavedKeys = uiState.selectedSavedKeys
    val isDraggingSaved = uiState.isDraggingSaved
    val comicProgressList = uiState.data.comicProgress
    val collectionCount = uiState.data.collectionCount
    val savedCount = uiState.data.savedCount
    val filters = listOf("Semua ($collectionCount)", "Disimpan ($savedCount)")

    // The grid mutates this list directly while dragging; it mirrors
    // the ViewModel's persisted order whenever no drag is in flight.
    val savedOrderKeys = remember { mutableStateListOf<String>() }
    LaunchedEffect(uiState.data.savedOrderKeys, isDraggingSaved) {
        if (!isDraggingSaved &&
            savedOrderKeys.toList() != uiState.data.savedOrderKeys
        ) {
            savedOrderKeys.clear()
            savedOrderKeys.addAll(uiState.data.savedOrderKeys)
        }
    }

    // Activation is this tab's entry refresh: it reloads and starts
    // the change collector, gated to while the tab is active.
    LaunchedEffect(isActiveTab) { viewModel.onActiveTabChange(isActiveTab) }
    // A far tab jump disposes this screen without isActiveTab ever
    // flipping false; dispose must still cancel the collector.
    DisposableEffect(Unit) {
        onDispose { viewModel.onActiveTabChange(false) }
    }

    LazyColumn(
        userScrollEnabled = !isDraggingSaved,
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            .padding(horizontal = 16.dp)
    ) {

        item {
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "Perpustakaan",
                color = TextPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Semua ceritamu, tersimpan di satu tempat.",
                color = TextSecondary,
                fontSize = 13.sp
            )
            Spacer(modifier = Modifier.height(16.dp))
        }

        // Local cap dropped oldest entries: say so, with a
        // dismiss, instead of losing progress/meta silently.
        GuestStorage.capDropNotice?.let { notice ->
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = CardDark,
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = notice,
                            color = TextPrimary,
                            fontSize = 13.sp
                        )
                        TextButton(
                            onClick = {
                                GuestStorage.dismissCapDropNotice()
                            }
                        ) {
                            Text("Mengerti")
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }

        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = CardDark,
                shape = RoundedCornerShape(14.dp),
                border = androidx.compose.foundation.BorderStroke(0.dp, Color.Transparent)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = "$collectionCount",
                            color = TextPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Koleksi",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    }

                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .height(36.dp)
                            .background(DividerDark)
                    )

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = "$savedCount",
                            color = TextPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Disimpan",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                filters.forEachIndexed { idx, filter ->
                    val isSelected = selectedFilterIndex == idx
                    Surface(
                        modifier = Modifier.clickable { viewModel.onFilterSelected(idx) },
                        color = if (isSelected) MintPrimary else ButtonDarkBg,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = filter,
                            color = if (isSelected) Color.Black else Color.White,
                            fontSize = 12.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(20.dp))
        }

        if (selectedFilterIndex == 0) {
            item {
                SectionHeader(title = "Lanjutkan Membaca")
                Spacer(modifier = Modifier.height(10.dp))
            }

            val readingNovels = uiState.data.readingNovels
            if (readingNovels.isEmpty() && comicProgressList.isEmpty()) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = CardDark,
                        shape = RoundedCornerShape(12.dp),
                        border = androidx.compose.foundation.BorderStroke(0.dp, Color.Transparent)
                    ) {
                        Text(
                            text = "Belum ada novel atau komik yang sedang dibaca. Buka cerita apa saja lalu ketuk Mulai Baca!",
                            color = TextMuted,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
            }
            items(comicProgressList.size, key = { "cp_${comicProgressList[it].comicId}" }) { idx ->
                val entry = comicProgressList[idx]
                val pct = ((entry.effectivePosition.toFloat() / entry.totalChapters.coerceAtLeast(1)) * 100).toInt().coerceIn(0, 100)
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 5.dp)
                        .clickable {
                            viewModel.onComicOpened(entry)
                            onComicClick(entry.comicId)
                        },
                    color = CardDark,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "KOMIK · SEDANG DIBACA",
                                color = CyanAccent,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.5.sp
                            )
                            Text(
                                text = "Lanjut Baca ›",
                                color = MintPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.clickable {
                                    viewModel.onComicOpened(entry)
                                    onReadComicChapter(
                                        entry.comicId,
                                        entry.resumeChapterOrPosition,
                                        entry.resumeIsPosition
                                    )
                                }
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                modifier = Modifier
                                    .width(46.dp)
                                    .height(64.dp),
                                shape = RoundedCornerShape(6.dp),
                                color = CardDarkSecondary
                            ) {
                                NetworkImage(
                                    url = entry.coverUrl,
                                    contentDescription = entry.title,
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop,
                                    fallbackTitle = entry.title
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = entry.title,
                                    color = TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Ch. ${entry.displayChapter} · ${entry.effectivePosition}/${entry.totalChapters} · $pct%",
                                    color = TextSecondary,
                                    fontSize = 11.sp
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                LinearProgressIndicator(
                                    progress = { (entry.effectivePosition.toFloat() / entry.totalChapters.coerceAtLeast(1)).coerceIn(0f, 1f) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(2.dp)),
                                    color = MintPrimary,
                                    trackColor = DividerDark
                                )
                            }
                        }
                    }
                }
            }
            items(readingNovels.size) { index ->
                val novel = readingNovels[index]
                val progress = novel.readingProgress
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 5.dp)
                        .clickable { onNovelClick(novel.id) },
                    color = CardDark,
                    shape = RoundedCornerShape(12.dp),
                    border = androidx.compose.foundation.BorderStroke(0.dp, Color.Transparent)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "SEDANG DIBACA",
                                color = MintSecondary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.5.sp
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = "Lanjut Baca ›",
                                    color = MintPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.clickable {
                                        val ch = progress?.currentChapter?.takeIf { c ->
                                            novel.chaptersList.any { it.number == c }
                                        } ?: 1
                                        onReadChapter(novel.id, ch)
                                    }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                modifier = Modifier.size(width = 48.dp, height = 66.dp),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                NetworkImage(
                                    url = novel.coverUrl,
                                    contentDescription = novel.title,
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = novel.title,
                                    color = TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(text = novel.status, color = CyanAccent, fontSize = 11.sp)
                                }
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = progress?.lastReadText ?: "Terakhir dibaca hari ini",
                                    color = TextMuted,
                                    fontSize = 11.sp
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        if (progress != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = novel.displayChapterNumber(progress.currentChapter),
                                    color = TextSecondary,
                                    fontSize = 11.sp
                                )
                                Text(
                                    text = "${progress.percentage}%",
                                    color = TextSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))

                            LinearProgressIndicator(
                                progress = { progress.percentage / 100f },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(2.dp)),
                                color = MintPrimary,
                                trackColor = ButtonDarkBg
                            )
                        }
                    }
                }
            }
            item { Spacer(modifier = Modifier.height(16.dp)) }
        }

        if (selectedFilterIndex != 2) {
            val itemMap = uiState.data.savedItemMap
            val orderedKeys = uiState.data.orderedKeys
            val allSelected = orderedKeys.isNotEmpty() &&
                orderedKeys.all { it in selectedSavedKeys }

            item {
                SectionHeader(
                    title = "Disimpan untuk Nanti",
                    trailingText = if (orderedKeys.isEmpty()) null else if (isManagingSaved) "Selesai" else "Kelola ›",
                    onTrailingClick = { viewModel.onManageSavedToggle() }
                )
                if (isManagingSaved && orderedKeys.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    ManageCollectionToolbar(
                        allSelected = allSelected,
                        selectedCount = selectedSavedKeys.size,
                        onToggleSelectAll = { viewModel.onToggleSelectAllSaved() },
                        onDeleteSelected = { viewModel.onDeleteSelectedSaved() }
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
            }

            if (orderedKeys.isEmpty()) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = CardDark,
                        shape = RoundedCornerShape(12.dp),
                        border = androidx.compose.foundation.BorderStroke(0.dp, Color.Transparent)
                    ) {
                        Text(
                            text = "Belum ada novel atau komik disimpan. Ketuk Simpan di halaman detail untuk menyimpan.",
                            color = TextMuted,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
            }

            if (orderedKeys.isNotEmpty()) {
                item(key = "saved_grid_container") {
                    ManageableCollectionGrid(
                        itemMap = itemMap,
                        orderKeys = savedOrderKeys,
                        orderedKeys = orderedKeys,
                        isManaging = isManagingSaved,
                        selectedKeys = selectedSavedKeys,
                        onToggleSelect = { viewModel.onToggleSavedSelection(it) },
                        onItemClick = { itemObj ->
                            when (val payload = itemObj.payload) {
                                is ComicItem -> onComicClick(payload.id)
                                is Novel -> onNovelClick(payload.id)
                            }
                        },
                        onDraggingChange = { viewModel.onDraggingSavedChange(it) },
                        onPersistOrder = { viewModel.onPersistSavedOrder(it) }
                    )
                }
            }
            item { Spacer(modifier = Modifier.height(16.dp)) }
        }

        if (selectedFilterIndex == 0) {
            item {
                SectionHeader(title = "Selesai Dibaca")
                Spacer(modifier = Modifier.height(10.dp))

                val finishedNovel = uiState.data.finishedNovel
                if (finishedNovel == null) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = CardDark,
                        shape = RoundedCornerShape(12.dp),
                        border = androidx.compose.foundation.BorderStroke(0.dp, Color.Transparent)
                    ) {
                        Text(
                            text = "Belum ada novel yang selesai dibaca.",
                            color = TextMuted,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(30.dp))
                } else {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    color = CardDark,
                    shape = RoundedCornerShape(12.dp),
                    border = androidx.compose.foundation.BorderStroke(0.dp, Color.Transparent)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onNovelClick(finishedNovel.id) },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                modifier = Modifier.size(width = 48.dp, height = 66.dp),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                NetworkImage(
                                    url = finishedNovel.coverUrl,
                                    contentDescription = finishedNovel.title,
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = finishedNovel.title,
                                    color = TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(3.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(text = finishedNovel.status, color = CyanAccent, fontSize = 11.sp)
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(text = "· ${finishedNovel.chapters} ch", color = TextMuted, fontSize = 11.sp)
                                }
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "1200 / 1200 chapters · 100% selesai",
                                    color = TextMuted,
                                    fontSize = 11.sp
                                )
                            }
                            Icon(
                                imageVector = LiterateIcons.ChevronRight,
                                contentDescription = null,
                                tint = TextMuted,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        HorizontalDivider(color = DividerDark, thickness = 0.5.dp)
                        Spacer(modifier = Modifier.height(10.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = TextMuted,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Bacaan dituntaskan",
                                color = TextMuted,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(30.dp))
                }
            }
        }
    }
}

