package com.literate.novel.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.literate.novel.data.ComicChapter
import com.literate.novel.ui.components.LiterateIcons
import com.literate.novel.ui.components.NetworkImage
import com.literate.novel.ui.components.SystemBarsFullscreenEffect
import com.literate.novel.ui.theme.*
import com.literate.novel.ui.viewmodel.ComicReaderViewModel
import com.literate.novel.ui.viewmodel.ComicStreamEntry
import com.literate.novel.ui.viewmodel.comicProgressFraction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.lifecycle.viewmodel.initializer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun ComicReaderScreen(
    comicId: String,
    initialChapterNumber: Int,
    onBackClick: () -> Unit,
    // True when initialChapterNumber is an unresolved cloud
    // position, not a provider identity (see ComicProgressEntry).
    initialChapterIsPosition: Boolean = false,
    // Stored chapter path for resume; wins over identity/position
    // when a provider refresh renumbered chapters.
    initialChapterPath: String = ""
) {
    // Keyed per target like Reader: a different comic/entry
    // chapter gets its own ViewModel; chapter changes inside one
    // visit stay in this instance. See ComicReaderViewModel.
    val viewModel: ComicReaderViewModel = viewModel(
        key = "comic_reader_${comicId}_${initialChapterNumber}_" +
            "${initialChapterIsPosition}_$initialChapterPath",
        factory = viewModelFactory {
            initializer {
                ComicReaderViewModel(
                    comicId, initialChapterNumber, initialChapterIsPosition,
                    initialChapterPath = initialChapterPath
                )
            }
        }
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(
        comicId, initialChapterNumber, initialChapterIsPosition,
        initialChapterPath
    ) {
        viewModel.onEntry()
    }
    DisposableEffect(
        comicId, initialChapterNumber, initialChapterIsPosition,
        initialChapterPath
    ) {
        onDispose { viewModel.onLeave() }
    }

    val data = uiState.data
    val appSettings = data.appSettings
    val isFullscreen = uiState.isFullscreen
    SystemBarsFullscreenEffect(isFullscreen && appSettings.fullscreenReader)
    val readerView = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(readerView, appSettings.keepScreenOn) {
        readerView.keepScreenOn = appSettings.keepScreenOn
        onDispose { readerView.keepScreenOn = false }
    }

    // Back leaves the reader; it does not only reveal chrome
    // (tap already toggles fullscreen).
    BackHandler { onBackClick() }

    val comic = data.comic
    if (comic == null) {
        // Catalog not loaded yet (or unknown id): entry collection
        // above still runs, so the reader appears once it lands
        // instead of crashing on comics.first() as pre-ViewModel.
        Box(
            modifier = Modifier.fillMaxSize().background(BgDark),
            contentAlignment = Alignment.Center
        ) {
            if (uiState.loadError) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "Gagal memuat halaman komik",
                        color = TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = { viewModel.onRetry() },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MintPrimary,
                            contentColor = OnMintPrimary
                        ),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("Coba Lagi", fontWeight = FontWeight.Bold)
                    }
                }
            } else {
                CircularProgressIndicator(color = MintPrimary, strokeWidth = 2.5.dp)
            }
        }
        return
    }
    val chapters = comic.chapters
    val currentChapterNumber = uiState.currentChapterNumber
    val streamEntries = uiState.streamEntries
    val isLoadingPages = uiState.isLoadingPages
    val loadError = uiState.loadError
    val isAppendingNext = uiState.isAppendingNext
    val showChapterListDialog = uiState.showChapterListDialog

    var zoomScale by remember { mutableStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    var readerSize by remember { mutableStateOf(IntSize.Zero) }

    // Saveable so chapter scroll survives process death even if
    // the async prefs scroll save never reached disk.
    val listState = rememberSaveable(
        comicId, currentChapterNumber,
        saver = LazyListState.Saver
    ) { LazyListState() }
    // Saveable together with the list state (see ReaderScreen):
    // a restored flag stops the prefs effect, including its
    // scroll-to-top branch, from clobbering the bundle position.
    var restoredScrollForChapter by rememberSaveable(
        comicId, currentChapterNumber
    ) {
        mutableStateOf(false)
    }

    val activeChapterNumber by remember(streamEntries, listState) {
        derivedStateOf {
            streamEntries.getOrNull(listState.firstVisibleItemIndex)
                ?.chapterNumber ?: currentChapterNumber
        }
    }
    val activeIndex = remember(chapters, activeChapterNumber) {
        val exact = chapters.indexOfFirst { it.number == activeChapterNumber }
        if (exact >= 0) exact else 0
    }
    val activeChapter: ComicChapter? = chapters.getOrNull(activeIndex)

    val saveCurrentComicProgress = {
        viewModel.onSaveProgress(
            activeChapterNumber = activeChapterNumber,
            firstVisibleIndex = listState.firstVisibleItemIndex,
            firstVisibleScrollOffset = listState.firstVisibleItemScrollOffset,
            lastVisibleIndex =
                listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        )
    }

    DisposableEffect(comicId, currentChapterNumber) {
        onDispose { saveCurrentComicProgress() }
    }

    LaunchedEffect(
        comicId, currentChapterNumber,
        streamEntries.isNotEmpty(), isLoadingPages
    ) {
        if (isLoadingPages || streamEntries.isEmpty() ||
            restoredScrollForChapter
        ) return@LaunchedEffect
        val saved = viewModel.savedScrollPosition()
        if (saved != null && saved.chapterNumber == currentChapterNumber) {
            val safeIdx = saved.itemIndex.coerceIn(
                0, (streamEntries.size - 1).coerceAtLeast(0)
            )
            listState.scrollToItem(safeIdx, saved.scrollOffset.coerceAtLeast(0))
        } else {
            listState.scrollToItem(0, 0)
            saveCurrentComicProgress()
        }
        restoredScrollForChapter = true
    }

    LaunchedEffect(comicId, currentChapterNumber, streamEntries.size, isLoadingPages) {
        if (isLoadingPages || streamEntries.isEmpty()) return@LaunchedEffect
        snapshotFlow {
            listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        }.collectLatest { lastVis ->
            viewModel.onLastVisibleChanged(lastVis)
        }
    }

    LaunchedEffect(comicId, currentChapterNumber, streamEntries.size) {
        if (streamEntries.isEmpty()) return@LaunchedEffect
        snapshotFlow {
            listState.firstVisibleItemIndex to
                listState.firstVisibleItemScrollOffset
        }.collectLatest {
            delay(250)
            saveCurrentComicProgress()
        }
    }

    val progressFraction by remember(
        comicId, currentChapterNumber, streamEntries.size, listState
    ) {
        derivedStateOf {
            val info = listState.layoutInfo
            comicProgressFraction(
                entries = streamEntries,
                activeChapterNumber = activeChapterNumber,
                firstVisibleIndex = listState.firstVisibleItemIndex,
                firstVisibleScrollOffset = listState.firstVisibleItemScrollOffset,
                lastVisibleIndex =
                    info.visibleItemsInfo.lastOrNull()?.index
                        ?: listState.firstVisibleItemIndex,
                totalItemsCount = info.totalItemsCount,
                firstVisibleItemSize =
                    info.visibleItemsInfo.firstOrNull()?.size ?: 0,
                lastVisibleItemBottom =
                    info.visibleItemsInfo.lastOrNull()
                        ?.let { it.offset + it.size } ?: 0,
                viewportEndOffset = info.viewportEndOffset
            )
        }
    }
    // Any real scroll shows at least 1%: a long chapter's first
    // page can be a fraction of a percent.
    val progressPercent = (progressFraction * 100f).roundToInt()
        .coerceIn(if (progressFraction > 0f) 1 else 0, 100)

    val hasPrev = activeIndex > 0
    val hasNext = activeIndex < chapters.lastIndex

    LaunchedEffect(
        comicId, activeChapterNumber, progressPercent, isLoadingPages, hasNext
    ) {
        if (!isLoadingPages && !hasNext && progressPercent >= 100) {
            viewModel.onMarkFinished(activeChapterNumber)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            // Side cutout (landscape large screens) must not cover
            // pages, including fullscreen where the bars are hidden;
            // top/bottom insets stay with the bars below.
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
    ) {

        if (!isFullscreen) {
            Surface(
                color = SurfaceDark,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBackClick) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Kembali",
                            tint = TextPrimary
                        )
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = comic.title,
                            color = TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = activeChapter?.title ?: "Chapter $activeChapterNumber",
                            color = TextSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Surface(
                        modifier = Modifier
                            .padding(end = 6.dp)
                            .minimumInteractiveComponentSize()
                            .size(32.dp)
                            .semantics(mergeDescendants = true) {
                                role = Role.Button
                            }
                            .clickable { viewModel.onFullscreenChange(true) },
                        color = Color(0xFF000000),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = LiterateIcons.Fullscreen,
                                contentDescription = "Layar Penuh",
                                tint = Color(0xFFFFFFFF),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    if (activeChapter != null) {
                        val dlTarget = activeChapter
                        val isDl = dlTarget.path in data.downloadedChapterPaths
                        val isDlNow = dlTarget.path in data.downloadingChapterPaths
                        Surface(
                            modifier = Modifier
                                .padding(end = 6.dp)
                                .minimumInteractiveComponentSize()
                                .size(32.dp)
                                .semantics(mergeDescendants = true) {
                                    role = Role.Button
                                    contentDescription = when {
                                        isDlNow -> "Mengunduh chapter, ketuk untuk membatalkan"
                                        isDl -> "Chapter tersimpan offline"
                                        else -> "Unduh chapter"
                                    }
                                }
                                .clickable { viewModel.onDownloadToggle(dlTarget) },
                            color = Color(0xFF000000),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                when {
                                    isDlNow -> CircularProgressIndicator(
                                        color = Color(0xFFFFFFFF),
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
                                        tint = Color(0xFFFFFFFF),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }

                    IconButton(onClick = { viewModel.onChapterListShown() }) {
                        Icon(
                            imageVector = Icons.Default.Menu,
                            contentDescription = "Daftar Chapter",
                            tint = TextPrimary
                        )
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .onSizeChanged { readerSize = it }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { viewModel.onToggleFullscreen() },
                        onDoubleTap = { tap ->
                            if (zoomScale > 1.05f) {
                                zoomScale = 1f
                                panOffset = Offset.Zero
                            } else {
                                zoomScale = 2f
                                val maxX = (readerSize.width * (zoomScale - 1f)) / 2f
                                val maxY = (readerSize.height * (zoomScale - 1f)) / 2f
                                val targetX = ((readerSize.width / 2f) - tap.x) * (zoomScale - 1f)
                                val targetY = ((readerSize.height / 2f) - tap.y) * (zoomScale - 1f)
                                panOffset = Offset(
                                    x = targetX.coerceIn(-maxX, maxX),
                                    y = targetY.coerceIn(-maxY, maxY)
                                )
                            }
                        }
                    )
                }
                .pointerInput(readerSize) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.count { it.pressed }
                            if (pressed >= 2) {
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                val newScale = (zoomScale * zoomChange).coerceIn(1f, 10f)
                                val maxX = (readerSize.width * (newScale - 1f)) / 2f
                                val maxY = (readerSize.height * (newScale - 1f)) / 2f
                                zoomScale = newScale
                                panOffset = if (newScale <= 1.01f) {
                                    Offset.Zero
                                } else {
                                    Offset(
                                        x = (panOffset.x + panChange.x).coerceIn(-maxX, maxX),
                                        y = (panOffset.y + panChange.y).coerceIn(-maxY, maxY)
                                    )
                                }
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            } else if (pressed == 1 && zoomScale > 1.05f) {
                                val panChange = event.calculatePan()
                                val maxX = (readerSize.width * (zoomScale - 1f)) / 2f
                                val maxY = (readerSize.height * (zoomScale - 1f)) / 2f
                                val canPanY = (panChange.y > 0f && panOffset.y < maxY - 0.5f) ||
                                    (panChange.y < 0f && panOffset.y > -maxY + 0.5f)
                                val canPanX = (panChange.x > 0f && panOffset.x < maxX - 0.5f) ||
                                    (panChange.x < 0f && panOffset.x > -maxX + 0.5f)
                                val newX = (panOffset.x + panChange.x).coerceIn(-maxX, maxX)
                                val newY = if (canPanY) {
                                    (panOffset.y + panChange.y).coerceIn(-maxY, maxY)
                                } else {
                                    panOffset.y
                                }
                                panOffset = Offset(newX, newY)
                                if (canPanY || (canPanX && kotlin.math.abs(panChange.x) > kotlin.math.abs(panChange.y))) {
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
        ) {
            when {
                isLoadingPages -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator(color = MintPrimary, strokeWidth = 2.5.dp)
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "Memuat halaman komik...",
                            color = TextSecondary,
                            fontSize = 13.sp
                        )
                    }
                }
                loadError || streamEntries.isEmpty() -> {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "Gagal memuat halaman komik",
                            color = TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = { viewModel.onRetry() },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MintPrimary,
                                contentColor = OnMintPrimary
                            ),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Icon(imageVector = Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Coba Lagi", fontWeight = FontWeight.Bold)
                        }
                    }
                }
                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = zoomScale
                                scaleY = zoomScale
                                translationX = panOffset.x
                                translationY = panOffset.y
                            }
                    ) {
                        itemsIndexed(
                            streamEntries,
                            key = { idx, item ->
                                when (item) {
                                    is ComicStreamEntry.Bridge -> "br_${item.chapterNumber}_$idx"
                                    is ComicStreamEntry.Page -> "pg_${item.chapterNumber}_${item.pageIdx}_${item.url}"
                                }
                            }
                        ) { _, entry ->
                            when (entry) {
                                is ComicStreamEntry.Bridge -> {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(SurfaceDark)
                                            .padding(vertical = 14.dp, horizontal = 16.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center
                                    ) {
                                        HorizontalDivider(modifier = Modifier.weight(1f), color = DividerDark)
                                        Text(
                                            text = "  ${entry.chapterTitle}  ",
                                            color = MintPrimary,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        HorizontalDivider(modifier = Modifier.weight(1f), color = DividerDark)
                                    }
                                }
                                is ComicStreamEntry.Page -> {
                                    NetworkImage(
                                        url = entry.url,
                                        contentDescription = "Halaman ${entry.pageIdx + 1}",
                                        modifier = Modifier.fillMaxWidth(),
                                        contentScale = ContentScale.FillWidth,
                                        showPlaceholderText = false,
                                        highRes = true
                                    )
                                }
                            }
                        }

                        if (isAppendingNext) {
                            item {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(
                                        color = MintPrimary,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (!isFullscreen) {
            Surface(
                color = SurfaceDark,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                ) {
                    LinearProgressIndicator(
                        progress = { progressFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp),
                        color = MintPrimary,
                        trackColor = DividerDark
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            onClick = { if (hasPrev) viewModel.onChapterSelected(chapters[activeIndex - 1].number) },
                            enabled = hasPrev
                        ) {
                            Text(
                                text = "‹ Prev",
                                color = if (hasPrev) TextPrimary else TextMuted,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        Surface(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .semantics(mergeDescendants = true) {
                                    role = Role.Button
                                    contentDescription = "Daftar Chapter"
                                }
                                .clickable { viewModel.onChapterListShown() },
                            color = BgDark,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            val chLabel = activeChapter?.title?.let { t ->
                                Regex("""(\d+(?:\.\d+)?)""").find(t)?.groupValues?.get(1)
                            } ?: activeChapterNumber.toString()
                            Text(
                                text = "Ch. $chLabel · $progressPercent%",
                                color = MintPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }

                        TextButton(
                            onClick = { if (hasNext) viewModel.onChapterSelected(chapters[activeIndex + 1].number) },
                            enabled = hasNext
                        ) {
                            Text(
                                text = "Next ›",
                                color = if (hasNext) MintPrimary else TextMuted,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }

    if (showChapterListDialog) {
        var dialogQuery by remember { mutableStateOf("") }
        var dialogLimit by remember { mutableStateOf(20) }
        val filteredDialogChapters = remember(chapters, dialogQuery, dialogLimit) {
            val q = dialogQuery.trim()
            if (q.isNotBlank()) {
                chapters.filter {
                    it.title.contains(q, ignoreCase = true) || it.number.toString() == q
                }.take(20)
            } else {
                chapters.take(dialogLimit)
            }
        }
        AlertDialog(
            onDismissRequest = { viewModel.onChapterListDismissed() },
            containerColor = CardDark,
            title = {
                Text(
                    text = "Daftar Chapter (${chapters.size})",
                    color = TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (chapters.size > 15) {
                        OutlinedTextField(
                            value = dialogQuery,
                            onValueChange = { dialogQuery = it },
                            placeholder = {
                                Text("Cari nomor chapter...", color = TextMuted, fontSize = 12.sp)
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(8.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = InputBg,
                                unfocusedContainerColor = InputBg,
                                focusedTextColor = TextPrimary,
                                unfocusedTextColor = TextPrimary,
                                focusedBorderColor = MintPrimary,
                                unfocusedBorderColor = Color.Transparent
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        itemsIndexed(filteredDialogChapters) { _, ch ->
                            val isCurrent = ch.number == activeChapter?.number
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .semantics(mergeDescendants = true) {
                                        role = Role.Button
                                    }
                                    .clickable {
                                        viewModel.onChapterSelected(ch.number)
                                    },
                                color = if (isCurrent) MintPrimary.copy(alpha = 0.16f) else InputBg,
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = ch.title,
                                    color = if (isCurrent) MintPrimary else TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                                )
                            }
                        }
                        if (dialogQuery.isBlank() && chapters.size > dialogLimit) {
                            item {
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { dialogLimit += 20 },
                                    color = ButtonDarkBg,
                                    shape = RoundedCornerShape(6.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 9.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "Muat +20 Chapter Lagi",
                                            color = MintSecondary,
                                            fontSize = 11.sp,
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
                TextButton(onClick = { viewModel.onChapterListDismissed() }) {
                    Text("Tutup", color = MintSecondary)
                }
            }
        )
    }
}
