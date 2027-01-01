package com.literate.novel.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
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
import com.literate.novel.ui.components.LiterateIcons
import com.literate.novel.ui.components.NetworkImage
import com.literate.novel.ui.components.SystemBarIconContrastEffect
import com.literate.novel.ui.components.SystemBarsFullscreenEffect
import com.literate.novel.ui.theme.*
import com.literate.novel.ui.viewmodel.ReaderViewModel
import com.literate.novel.ui.viewmodel.applyWordReplacements
import com.literate.novel.ui.viewmodel.filterReaderChapters
import com.literate.novel.ui.viewmodel.readerChapterIndex
import com.literate.novel.ui.viewmodel.shouldRestoreScroll
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlin.math.roundToInt

enum class ReaderThemeMode(
    val label: String,
    val bg: Color,
    val surface: Color,
    val border: Color,
    val text: Color,
    val muted: Color,
    val accent: Color
) {
    DARK(
        label = "Gelap",
        bg = Color(0xFF0B0E10),
        surface = Color(0xFF141C21),
        border = Color(0xFF26333B),
        text = Color(0xFFEDF2EF),
        muted = Color(0xFF9AA8A2),
        accent = Color(0xFF63E6BE)
    ),
    SEPIA(
        label = "Sepia",
        bg = Color(0xFFF5ECD7),
        surface = Color(0xFFEADDC2),
        border = Color(0xFFD6C5A3),
        text = Color(0xFF3B2F2F),
        muted = Color(0xFF6B5A4C),
        accent = Color(0xFF8B5A2B)
    ),
    LIGHT(
        label = "Terang",
        bg = Color(0xFFFFFFFF),
        surface = Color(0xFFF3F4F6),
        border = Color(0xFFE5E7EB),
        text = Color(0xFF111827),
        muted = Color(0xFF6B7280),
        accent = Color(0xFF0D9488)
    )
}

@Composable
fun ReaderScreen(
    novelId: String,
    initialChapterNumber: Int,
    onBackClick: () -> Unit
) {
    // Keyed per (novel, initial chapter) target: a different
    // target gets its own ViewModel and the outgoing one is
    // cancelled on dispose instead of being reset under the new
    // target. Chapter changes inside one visit stay in this
    // instance. See ReaderViewModel.
    val viewModel: ReaderViewModel = viewModel(
        key = "reader_${novelId}_$initialChapterNumber",
        factory = viewModelFactory {
            initializer {
                ReaderViewModel(novelId, initialChapterNumber)
            }
        }
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(novelId, initialChapterNumber) {
        viewModel.onEntry()
    }
    DisposableEffect(novelId, initialChapterNumber) {
        onDispose { viewModel.onLeave() }
    }

    val data = uiState.data
    val appSettings = data.appSettings
    val isFullscreen = uiState.isFullscreen
    SystemBarsFullscreenEffect(
        isFullscreen && appSettings.fullscreenReader
    )

    // Back leaves the reader; it does not only reveal chrome
    // (tap already toggles fullscreen).
    BackHandler { onBackClick() }

    val novel = data.novel
    if (novel == null) {
        // Unknown id and an empty catalog: show an empty state
        // instead of crashing on novels.first(). Entry
        // collection above still runs, so the reader appears
        // when the catalogue arrives.
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("Novel tidak ditemukan")
                Spacer(modifier = Modifier.height(12.dp))
                Button(onClick = onBackClick) { Text("Kembali") }
            }
        }
        return
    }
    val chapters = novel.chaptersList
    val currentChapterNumber = uiState.currentChapterNumber
    val isLoadingContent = uiState.isLoadingContent
    val loadFinished = uiState.loadFinished
    val loadError = uiState.loadError
    val appendedChapters = uiState.appendedChapters
    // Content notice wins; a title-only failure still labels
    // the raw title instead of passing it off as translated.
    val translationNotice = uiState.translationNotice
        ?: uiState.titleTranslationNotice
    val isAppendingNext = uiState.isAppendingNext
    val wordRules = uiState.wordRules

    val themeMode = remember(uiState.themeName) {
        ReaderThemeMode.entries.find { it.name == uiState.themeName }
            ?: ReaderThemeMode.DARK
    }
    // Sepia/Light surfaces sit behind the transparent system bars;
    // switch to dark bar icons there (restored on exit).
    SystemBarIconContrastEffect(lightBars = themeMode != ReaderThemeMode.DARK)
    val fontSizeSp = uiState.fontSizeSp
    val lineHeightMultiplier = uiState.lineHeightMultiplier
    val useSerifFont = uiState.useSerifFont

    // Scroll state is platform state and stays in the composable,
    // reset per chapter as before. rememberSaveable + the
    // LazyListState saver survive process death: the exact index
    // and offset come back from saved instance state even when the
    // debounced SharedPreferences scroll save (apply(), async)
    // never reached disk before the kill (review 23 Dec 2026).
    val listState = rememberSaveable(
        novelId, currentChapterNumber,
        saver = LazyListState.Saver
    ) {
        LazyListState()
    }

    val currentIndex = remember(chapters, currentChapterNumber) {
        readerChapterIndex(chapters, currentChapterNumber)
    }
    val currentChapter = chapters.getOrNull(currentIndex)
    val isLoadingChaptersForThis = data.isLoadingChapters

    // Paragraphs arrive pre-split from the ViewModel (split off
    // the main thread); composition only applies word rules.
    val paragraphs = remember(uiState.chapterParagraphs, wordRules) {
        val raw = uiState.chapterParagraphs
        if (wordRules.isEmpty()) raw
        else raw.map { applyWordReplacements(it, wordRules) }
    }

    val displayChapterTitle = remember(
        uiState.translatedChapterTitle, wordRules
    ) {
        if (wordRules.isEmpty()) {
            uiState.translatedChapterTitle
        } else {
            applyWordReplacements(
                uiState.translatedChapterTitle, wordRules
            )
        }
    }
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(view, appSettings.keepScreenOn) {
        view.keepScreenOn = appSettings.keepScreenOn
        onDispose { view.keepScreenOn = false }
    }
    val activeFontFamily = remember(
        useSerifFont,
        appSettings.readerFontStyle,
        appSettings.customFontPath,
        uiState.customFontFamily
    ) {
        when {
            appSettings.readerFontStyle == "CUSTOM" ->
                uiState.customFontFamily
                    ?: if (useSerifFont) FontFamily.Serif
                    else FontFamily.SansSerif
            appSettings.readerFontStyle == "SERIF" || useSerifFont ->
                FontFamily.Serif
            appSettings.readerFontStyle == "MONO" ->
                FontFamily.Monospace
            else -> FontFamily.SansSerif
        }
    }
    val bodyTextStyle = remember(
        fontSizeSp, lineHeightMultiplier, activeFontFamily, themeMode
    ) {
        androidx.compose.ui.text.TextStyle(
            color = themeMode.text,
            fontSize = fontSizeSp.sp,
            lineHeight = (fontSizeSp * lineHeightMultiplier).sp,
            letterSpacing = 0.15.sp,
            fontFamily = activeFontFamily
        )
    }

    // Saveable together with the list state, same inputs: after
    // process death the bundle position is exact, and a restored
    // flag stops the prefs-based effect below from overwriting it
    // with a staler debounced save.
    var scrollRestored by rememberSaveable(novelId, currentChapterNumber) {
        mutableStateOf(false)
    }
    LaunchedEffect(
        novelId, currentChapterNumber, paragraphs.size,
        loadFinished
    ) {
        val saved = viewModel.savedScrollPosition()
        if (shouldRestoreScroll(
                alreadyRestored = scrollRestored,
                saved = saved,
                currentChapterNumber = currentChapterNumber,
                paragraphCount = paragraphs.size,
                loadFinished = loadFinished
            ) && saved != null
        ) {
            val safeIdx = saved.itemIndex
                .coerceIn(0, paragraphs.size)
            listState.scrollToItem(safeIdx, saved.scrollOffset)
            // Flag only after the scroll lands: a partial
            // growing the list cancels this effect mid-scroll,
            // and the retry must still be allowed.
            scrollRestored = true
            viewModel.onScrollRestored()
        } else if (loadFinished && paragraphs.isNotEmpty() &&
            !scrollRestored
        ) {
            // No prefs position to restore (none, zero, or another
            // chapter): close the restore phase anyway. Otherwise
            // the saveable flag stays false while the user scrolls,
            // and after process death an intermediate prefs save
            // would overwrite the exact bundle position.
            scrollRestored = true
            viewModel.onScrollRestored()
        }
    }

    LaunchedEffect(novelId, currentChapterNumber, listState) {
        snapshotFlow {
            listState.firstVisibleItemIndex to
                listState.firstVisibleItemScrollOffset
        }
            .debounce(350L)
            .collectLatest { (idx, offset) ->
                viewModel.onScrollPositionChanged(
                    currentChapterNumber, idx, offset
                )
            }
    }

    DisposableEffect(novelId, currentChapterNumber, listState) {
        onDispose {
            viewModel.onScrollPositionChanged(
                currentChapterNumber,
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset
            )
        }
    }

    val visibleChapterState by remember(
        novelId,
        currentChapterNumber,
        isLoadingContent,
        paragraphs.size,
        appendedChapters,
        listState
    ) {
        derivedStateOf {
            val baseNum = currentChapter?.number ?: currentChapterNumber
            val baseTitle = displayChapterTitle
            val info = listState.layoutInfo
            val visible = info.visibleItemsInfo
            if (paragraphs.isEmpty() || info.totalItemsCount <= 0) {
                Triple(baseNum, baseTitle, 0f)
            } else {
                data class ChRange(
                    val num: Int,
                    val title: String,
                    val startIdx: Int,
                    val endIdx: Int
                )
                val ranges = ArrayList<ChRange>(
                    1 + appendedChapters.size
                )
                var cursor = 0
                ranges.add(
                    ChRange(baseNum, baseTitle, 0, paragraphs.size)
                )
                cursor = paragraphs.size + 1
                for ((nextCh, nextParas) in appendedChapters) {
                    val s = cursor
                    val e = s + nextParas.size
                    val t = if (wordRules.isEmpty()) {
                        nextCh.title
                    } else {
                        applyWordReplacements(nextCh.title, wordRules)
                    }
                    ranges.add(ChRange(nextCh.number, t, s, e))
                    cursor = e + 1
                }
                val firstIdx = listState.firstVisibleItemIndex
                val firstOffset =
                    listState.firstVisibleItemScrollOffset
                val lastVisible = visible.lastOrNull()?.index ?: 0
                val active = ranges.firstOrNull {
                    firstIdx in it.startIdx..it.endIdx
                } ?: ranges.last()
                val localTotal = active.endIdx - active.startIdx + 1
                val localFirst = (firstIdx - active.startIdx)
                    .coerceAtLeast(0)
                val raw = when {
                    firstIdx == active.startIdx && firstOffset == 0 ->
                        0f
                    lastVisible >= active.endIdx &&
                        (active == ranges.last() ||
                            firstIdx >= active.startIdx) -> 1f
                    else -> {
                        val maxFirst = (localTotal - visible.size)
                            .coerceAtLeast(1)
                        (localFirst.toFloat() / maxFirst.toFloat())
                            .coerceIn(0f, 0.99f)
                    }
                }
                val frac = if (isLoadingContent &&
                    active.num == baseNum
                ) {
                    raw.coerceAtMost(0.95f)
                } else {
                    raw
                }
                Triple(active.num, active.title, frac)
            }
        }
    }
    val visibleChapterNumber = visibleChapterState.first
    val visibleChapterTitle = visibleChapterState.second
    val chapterProgressFraction = visibleChapterState.third
    val chapterProgressPercent =
        (chapterProgressFraction * 100f).roundToInt().coerceIn(0, 100)

    LaunchedEffect(novelId, visibleChapterNumber) {
        viewModel.onVisibleChapterChanged(visibleChapterNumber)
    }

    val hasPrev = currentIndex > 0
    val hasNext = currentIndex < chapters.lastIndex ||
        data.hasMoreChapters

    LaunchedEffect(
        novelId,
        visibleChapterNumber,
        chapterProgressPercent,
        isLoadingContent,
        chapters.size
    ) {
        viewModel.onChapterProgressChanged(
            visibleChapterNumber, chapterProgressPercent
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(themeMode.bg)
            // Side cutout (landscape large screens) must not cover
            // text, including fullscreen where the bars are hidden;
            // top/bottom insets stay with the bars below.
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
    ) {

        if (!isFullscreen) {
            Surface(
                color = themeMode.surface,
                border = BorderStroke(1.dp, themeMode.border),
                modifier = Modifier.fillMaxWidth()
            ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onBackClick,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Kembali",
                        tint = themeMode.text
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = novel.title,
                        color = themeMode.text,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = visibleChapterTitle,
                        color = themeMode.muted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                IconButton(
                    onClick = { viewModel.onChapterListDialogShown() },
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Menu,
                        contentDescription = "Daftar Chapter",
                        tint = themeMode.text
                    )
                }

                if (currentChapter != null) {
                    val isDl = currentChapter.number in uiState.data.downloadedChapters
                    val isDlNow = currentChapter.number in uiState.data.downloadingChapters
                    Surface(
                        modifier = Modifier
                            .padding(end = 5.dp)
                            .size(48.dp)
                            .semantics(mergeDescendants = true) {
                                role = Role.Button
                                contentDescription = when {
                                    isDlNow ->
                                        "Mengunduh chapter, ketuk untuk membatalkan"
                                    isDl -> "Chapter tersimpan offline"
                                    else -> "Unduh chapter"
                                }
                                if (isDl && !isDlNow) disabled()
                            }
                            .clickable(enabled = !(isDl && !isDlNow)) {
                                viewModel.onDownloadCurrentChapterClick()
                            },
                        color = themeMode.bg,
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            when {
                                isDlNow -> CircularProgressIndicator(
                                    color = themeMode.text,
                                    strokeWidth = 1.5.dp,
                                    modifier = Modifier.size(14.dp)
                                )
                                isDl -> Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Tersimpan",
                                    tint = themeMode.accent,
                                    modifier = Modifier.size(16.dp)
                                )
                                else -> Icon(
                                    imageVector = LiterateIcons.Download,
                                    contentDescription = "Unduh",
                                    tint = themeMode.text,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                Surface(
                    modifier = Modifier
                        .padding(end = 5.dp)
                        .size(48.dp)
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = "Ganti kata"
                        }
                        .clickable { viewModel.onWordReplaceDialogShown() },
                    color = themeMode.bg,
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = LiterateIcons.SwapHoriz,
                            contentDescription = "Ganti Kata",
                            tint = if (wordRules.isNotEmpty()) themeMode.accent else themeMode.text,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Surface(
                    modifier = Modifier
                        .padding(end = 5.dp)
                        .size(48.dp)
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = "Layar penuh"
                        }
                        .clickable { viewModel.onFullscreenChange(true) },
                    color = themeMode.bg,
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = LiterateIcons.Fullscreen,
                            contentDescription = "Layar Penuh",
                            tint = themeMode.text,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Surface(
                    modifier = Modifier
                        .padding(end = 6.dp)
                        .heightIn(min = 48.dp)
                        .widthIn(min = 48.dp)
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = "Pengaturan baca"
                        }
                        .clickable { viewModel.onSettingsDialogShown() },
                    color = themeMode.bg,
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(
                        text = "Aa",
                        color = themeMode.text,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                            .wrapContentHeight(Alignment.CenterVertically)
                    )
                }
            }
        }
        }

        // Stream triggers stay here (scroll is platform state);
        // the append decision and load live in the ViewModel.
        LaunchedEffect(
            novelId,
            currentChapterNumber,
            isLoadingContent,
            paragraphs.size,
            appSettings.autoNextChapterScroll
        ) {
            if (isLoadingContent || paragraphs.isEmpty() ||
                !appSettings.autoNextChapterScroll
            ) {
                return@LaunchedEffect
            }
            viewModel.onStreamReady()
            snapshotFlow {
                listState.layoutInfo.visibleItemsInfo
                    .lastOrNull()?.index ?: 0
            }.collectLatest { lastVis ->
                val total = listState.layoutInfo.totalItemsCount
                if (total > 0 && lastVis >= total - 8) {
                    viewModel.onNearEndOfStream()
                }
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { viewModel.onToggleFullscreen() })
                }
        ) {
            when {
                isLoadingContent -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator(
                            color = themeMode.accent,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(32.dp)
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "Memuat chapter...",
                            color = themeMode.muted,
                            fontSize = 13.sp
                        )
                    }
                }
                loadError || paragraphs.isEmpty() -> {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "Gagal memuat isi chapter",
                            color = themeMode.text,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Sumber novel tidak merespons atau menolak permintaan. Periksa koneksi, lalu coba lagi.",
                            color = themeMode.muted,
                            fontSize = 12.sp
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Button(
                            onClick = { viewModel.onRetryClick() },
                            modifier = Modifier.heightIn(min = 48.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MintPrimary,
                                contentColor = OnMintPrimary
                            ),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Coba Lagi", fontWeight = FontWeight.Bold)
                        }
                    }
                }
                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 22.dp, vertical = 24.dp),
                        verticalArrangement = Arrangement.spacedBy((fontSizeSp * 1.35f).coerceAtLeast(22f).dp)
                    ) {

                        item {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = "CHAPTER ${currentChapter?.number ?: currentChapterNumber}",
                                    color = themeMode.accent,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.6.sp
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = displayChapterTitle,
                                    color = themeMode.text,
                                    fontSize = (fontSizeSp + 4).sp,
                                    fontWeight = FontWeight.Bold,
                                    lineHeight = (fontSizeSp + 10).sp,
                                    fontFamily = if (useSerifFont) FontFamily.Serif else FontFamily.SansSerif
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                HorizontalDivider(color = themeMode.border, thickness = 1.dp)
                                if (translationNotice != null) {
                                    Spacer(modifier = Modifier.height(10.dp))
                                    Surface(
                                        color = themeMode.surface,
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = translationNotice,
                                            color = themeMode.muted,
                                            fontSize = 12.sp,
                                            lineHeight = 17.sp,
                                            modifier = Modifier.padding(10.dp)
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                            }
                        }

                        itemsIndexed(
                            items = paragraphs,
                            key = { idx, _ -> "p_$idx" },
                            contentType = { _, p -> if (p.startsWith("[[IMG:")) "img" else "para" }
                        ) { _, paragraph ->
                            ReaderParagraphItem(paragraph = paragraph, bodyTextStyle = bodyTextStyle)
                        }

                        appendedChapters.forEach { (nextCh, nextParas, nextNotice) ->
                            item(key = "br_${nextCh.number}") {
                                Column(modifier = Modifier.fillMaxWidth().padding(top = 18.dp)) {
                                    HorizontalDivider(color = themeMode.border, thickness = 1.dp)
                                    Spacer(modifier = Modifier.height(14.dp))
                                    Text(
                                        text = "CHAPTER ${nextCh.number}",
                                        color = themeMode.accent,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.6.sp
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = if (wordRules.isEmpty()) nextCh.title else applyWordReplacements(nextCh.title, wordRules),
                                        color = themeMode.text,
                                        fontSize = (fontSizeSp + 4).sp,
                                        fontWeight = FontWeight.Bold,
                                        lineHeight = (fontSizeSp + 10).sp,
                                        fontFamily = if (useSerifFont) FontFamily.Serif else FontFamily.SansSerif
                                    )
                                    Spacer(modifier = Modifier.height(10.dp))
                                    HorizontalDivider(color = themeMode.border, thickness = 1.dp)
                                    if (nextNotice != null) {
                                        Spacer(modifier = Modifier.height(10.dp))
                                        Surface(
                                            color = themeMode.surface,
                                            shape = RoundedCornerShape(14.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text(
                                                text = nextNotice,
                                                color = themeMode.muted,
                                                fontSize = 12.sp,
                                                lineHeight = 17.sp,
                                                modifier = Modifier.padding(10.dp)
                                            )
                                        }
                                    }
                                }
                            }
                            itemsIndexed(
                                items = nextParas,
                                key = { idx, _ -> "br_${nextCh.number}_p_$idx" },
                                contentType = { _, p -> if (p.startsWith("[[IMG:")) "img" else "para" }
                            ) { _, p ->
                                ReaderParagraphItem(paragraph = p, bodyTextStyle = bodyTextStyle)
                            }
                        }

                        if (isAppendingNext) {
                            item {
                                Box(
                                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(
                                        color = themeMode.accent,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }

                        item {
                            Spacer(modifier = Modifier.height(32.dp))
                        }
                    }
                }
            }
        }

        if (!isFullscreen) {
            Surface(
                color = themeMode.surface,
                modifier = Modifier.fillMaxWidth()
            ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
            ) {
                LinearProgressIndicator(
                    progress = { chapterProgressFraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp),
                    color = themeMode.accent,
                    trackColor = themeMode.border
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = viewModel::onPrevChapterClick,
                        enabled = hasPrev,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(
                            text = "‹ Prev",
                            color = if (hasPrev) themeMode.text else themeMode.muted,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Surface(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .semantics(mergeDescendants = true) {
                                role = Role.Button
                                contentDescription =
                                    "Chapter $visibleChapterNumber dari ${novel.chapters}, " +
                                        "$chapterProgressPercent persen. Ketuk untuk daftar chapter"
                            }
                            .clickable { viewModel.onChapterListDialogShown() },
                        color = themeMode.bg,
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(
                            text = "Ch. $visibleChapterNumber / ${novel.chapters} · $chapterProgressPercent%",
                            color = themeMode.text,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                .wrapContentHeight(Alignment.CenterVertically)
                        )
                    }

                    TextButton(
                        onClick = viewModel::onNextChapterClick,
                        enabled = hasNext && !isLoadingChaptersForThis,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(
                            text = "Next ›",
                            color = if (hasNext) themeMode.text else themeMode.muted,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
        }
    }

    ReaderDialogs(
        uiState = uiState,
        viewModel = viewModel,
        themeMode = themeMode,
        fontSizeSp = fontSizeSp,
        useSerifFont = useSerifFont,
        lineHeightMultiplier = lineHeightMultiplier,
        chapters = chapters,
        novel = novel,
        currentChapterNumber = currentChapter?.number,
        isLoadingChaptersForThis = isLoadingChaptersForThis,
        wordRules = wordRules
    )
}

@Composable
private fun ReaderParagraphItem(
    paragraph: String,
    bodyTextStyle: androidx.compose.ui.text.TextStyle
) {
    if (paragraph.startsWith("[[IMG:") && paragraph.endsWith("]]")) {
        val imgUrl = paragraph.removePrefix("[[IMG:").removeSuffix("]]").trim()
        if (imgUrl.isNotBlank()) {
            NetworkImage(
                url = imgUrl,
                contentDescription = "Ilustrasi",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .clip(RoundedCornerShape(14.dp)),
                contentScale = ContentScale.FillWidth,
                showPlaceholderText = false,
                highRes = true
            )
            return
        }
    }
    Text(
        text = paragraph,
        style = bodyTextStyle
    )
}
