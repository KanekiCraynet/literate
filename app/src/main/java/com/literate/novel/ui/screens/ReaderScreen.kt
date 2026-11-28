package com.literate.novel.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.literate.novel.data.AutoTranslator
import com.literate.novel.data.ChapterItem
import com.literate.novel.data.DownloadManager
import com.literate.novel.data.GuestStorage
import com.literate.novel.data.NovelRepository
import com.literate.novel.data.ReaderPrefs
import com.literate.novel.data.ReaderScrollPosition
import com.literate.novel.data.SakuraNovelApi
import com.literate.novel.data.WordReplaceRule
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import com.literate.novel.ui.components.LiterateIcons
import com.literate.novel.ui.components.NetworkImage
import com.literate.novel.ui.components.SystemBarsFullscreenEffect
import com.literate.novel.ui.theme.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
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
        bg = Color(0xFF000000),
        surface = Color(0xFF0E0E12),
        border = Color(0xFF1F1F26),
        text = Color(0xFFFFFFFF),
        muted = Color(0xFFA1A1AA),
        accent = MintPrimary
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

private sealed class NovelStreamEntry(
    val chapterNumber: Int,
    val chapterTitle: String
) {
    class Header(chapterNumber: Int, chapterTitle: String) :
        NovelStreamEntry(chapterNumber, chapterTitle)
    class Paragraph(chapterNumber: Int, chapterTitle: String, val text: String, val pIdx: Int) :
        NovelStreamEntry(chapterNumber, chapterTitle)
}

@Composable
fun ReaderScreen(
    novelId: String,
    initialChapterNumber: Int,
    onBackClick: () -> Unit
) {
    var isFullscreen by remember { mutableStateOf(NovelRepository.appSettings.fullscreenReader) }
    SystemBarsFullscreenEffect(isFullscreen && NovelRepository.appSettings.fullscreenReader)

    BackHandler {
        if (isFullscreen) isFullscreen = false else onBackClick()
    }

    val novel = NovelRepository.getNovelById(novelId) ?: NovelRepository.novels.first()
    val chapters = novel.chaptersList

    var currentChapterNumber by remember(novelId, initialChapterNumber) {
        mutableStateOf(initialChapterNumber.coerceAtLeast(1))
    }
    var chapterText by remember { mutableStateOf<String?>(null) }
    var appendedChapters by remember(novelId, currentChapterNumber) {
        mutableStateOf<List<Pair<ChapterItem, List<String>>>>(emptyList())
    }
    var isAppendingNext by remember(novelId, currentChapterNumber) { mutableStateOf(false) }
    var isLoadingContent by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf(false) }
    var retryKey by remember { mutableStateOf(0) }

    // Persisted Reader preferences (saved locally on device)
    val initialPrefs = remember { GuestStorage.loadReaderPrefs() }
    var themeMode by remember {
        mutableStateOf(
            ReaderThemeMode.entries.find { it.name == initialPrefs.themeName } ?: ReaderThemeMode.DARK
        )
    }
    var fontSizeSp by remember { mutableStateOf(initialPrefs.fontSizeSp) }
    var lineHeightMultiplier by remember { mutableStateOf(initialPrefs.lineHeightMultiplier) }
    var useSerifFont by remember { mutableStateOf(initialPrefs.useSerifFont) }

    LaunchedEffect(themeMode, fontSizeSp, lineHeightMultiplier, useSerifFont) {
        GuestStorage.saveReaderPrefs(
            ReaderPrefs(
                themeName = themeMode.name,
                fontSizeSp = fontSizeSp,
                lineHeightMultiplier = lineHeightMultiplier,
                useSerifFont = useSerifFont
            )
        )
    }

    var showSettingsDialog by remember { mutableStateOf(false) }
    var showChapterListDialog by remember { mutableStateOf(false) }
    var showWordReplaceDialog by remember { mutableStateOf(false) }

    // Per-novel custom word replacement rules (strictly scoped to this novelId)
    var wordRules by remember(novelId) {
        mutableStateOf(GuestStorage.loadWordReplacements(novelId))
    }

    // Fresh scroll state per chapter + restore saved position if opening same chapter
    val listState = remember(novelId, currentChapterNumber) { LazyListState() }
    val scope = rememberCoroutineScope()

    val currentIndex = remember(chapters, currentChapterNumber) {
        val exact = chapters.indexOfFirst { it.number == currentChapterNumber }
        if (exact >= 0) exact else 0
    }
    val currentChapter: ChapterItem? = chapters.getOrNull(currentIndex)
    val isLoadingChaptersForThis = NovelRepository.isLoadingChaptersFor(novelId)

    // Single sequential loader: fetch chapter list first if needed, then fetch chapter text.
    LaunchedEffect(novelId, currentChapterNumber, retryKey) {
        isLoadingContent = true
        loadError = false
        chapterText = null

        try {
            var latestNovel = NovelRepository.getNovelById(novelId)
            val wpSeriId = latestNovel?.sakuraSeriId ?: novelId.removePrefix("sn_").toIntOrNull()
            val isDirectSyo = novelId.startsWith("syo_")
            val needsChapterList = latestNovel?.chaptersList.isNullOrEmpty() ||
                (wpSeriId != null && latestNovel?.chaptersList.orEmpty().none { it.postId != null })

            if (needsChapterList) {
                if (isDirectSyo) {
                    // Don't block reader on TOC HTML for Syosetu — load chapter list in background!
                    scope.launch { NovelRepository.loadSakuraChaptersIfNeeded(novelId) }
                } else {
                    NovelRepository.loadSakuraChaptersIfNeeded(novelId)
                    latestNovel = NovelRepository.getNovelById(novelId)
                }
            }

            val latestChapters = latestNovel?.chaptersList.orEmpty()
            var targetCh = latestChapters.find { it.number == currentChapterNumber }
                ?: if (currentChapterNumber == 1) latestChapters.firstOrNull() else null
            if (targetCh == null && isDirectSyo) {
                val ncode = novelId.removePrefix("syo_")
                targetCh = ChapterItem(
                    currentChapterNumber,
                    "Chapter $currentChapterNumber",
                    "—",
                    "8 min read",
                    externalUrl = "https://ncode.syosetu.com/$ncode/$currentChapterNumber/"
                )
            }

            // If jumping directly to a chapter beyond page 1 on a SakuraNovel series, fetch that exact page
            if ((targetCh == null || targetCh.postId == null) && wpSeriId != null) {
                val targetPage = ((currentChapterNumber - 1) / 25) + 1
                val indexInPage = (currentChapterNumber - 1) % 25
                val pageResult = SakuraNovelApi.fetchChaptersForSeri(wpSeriId, page = targetPage, perPage = 25)
                targetCh = pageResult.chapters.getOrNull(indexInPage)
                    ?: pageResult.chapters.firstOrNull()
                    ?: targetCh
            }

            val resolvedCh = targetCh
                ?: ChapterItem(currentChapterNumber, "Chapter $currentChapterNumber", "—", "8 min read")

            val loaded = NovelRepository.loadChapterContent(novelId, resolvedCh) { partialText ->
                chapterText = partialText
                isLoadingContent = false
                loadError = false
            }
            if (!loaded.isNullOrBlank()) {
                chapterText = loaded
                loadError = false
                NovelRepository.updateReadingProgress(novelId, resolvedCh.number)

                // Pre-fetch next chapter in background for instant navigation
                val idx = latestChapters.indexOfFirst { it.number == resolvedCh.number }
                val nextCh = if (idx >= 0) latestChapters.getOrNull(idx + 1) else null
                if (NovelRepository.appSettings.autoPreloadNext && nextCh?.postId != null) {
                    scope.launch {
                        try {
                            SakuraNovelApi.fetchChapterContent(nextCh.postId)
                        } catch (_: Exception) {
                        }
                    }
                }
            } else {
                android.util.Log.e("LITERATE_NET", "Reader load failed novelId=$novelId ch=${resolvedCh.number} url=${resolvedCh.externalUrl} listSize=${latestChapters.size}")
                chapterText = null
                loadError = true
            }
        } catch (e: Exception) {
            android.util.Log.e("LITERATE_NET", "Reader exception novelId=$novelId: ${e.javaClass.simpleName}: ${e.message}")
            chapterText = null
            loadError = true
        } finally {
            isLoadingContent = false
        }
    }

    val rawParagraphs = remember(chapterText) {
        chapterText
            ?.split(Regex("""\n+"""))
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            ?: emptyList()
    }

    val paragraphs = remember(rawParagraphs, wordRules) {
        if (wordRules.isEmpty()) rawParagraphs
        else rawParagraphs.map { applyWordReplacements(it, wordRules) }
    }

    val rawChapterTitle = currentChapter?.title ?: "Chapter $currentChapterNumber"
    var translatedChapterTitle by remember(novelId, currentChapterNumber, rawChapterTitle) {
        mutableStateOf(rawChapterTitle)
    }
    LaunchedEffect(novelId, currentChapterNumber, rawChapterTitle) {
        if (rawChapterTitle.contains(Regex("""[\u3040-\u30FF\u4E00-\u9FFF\uAC00-\uD7AF]"""))) {
            val tr = AutoTranslator.translateEnToId(
                rawChapterTitle,
                cacheKey = "title_${novelId}_$currentChapterNumber"
            ).trim()
            if (tr.isNotBlank()) translatedChapterTitle = tr
        } else {
            translatedChapterTitle = rawChapterTitle
        }
    }
    val displayChapterTitle = remember(translatedChapterTitle, wordRules) {
        if (wordRules.isEmpty()) translatedChapterTitle else applyWordReplacements(translatedChapterTitle, wordRules)
    }
    val appSettings = NovelRepository.appSettings
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(view, appSettings.keepScreenOn) {
        view.keepScreenOn = appSettings.keepScreenOn
        onDispose { view.keepScreenOn = false }
    }
    val activeFontFamily = remember(
        useSerifFont,
        appSettings.readerFontStyle,
        appSettings.customFontPath
    ) {
        when {
            appSettings.readerFontStyle == "CUSTOM" ->
                NovelRepository.loadCustomFontFamily() ?: if (useSerifFont) FontFamily.Serif else FontFamily.SansSerif
            appSettings.readerFontStyle == "SERIF" || useSerifFont -> FontFamily.Serif
            appSettings.readerFontStyle == "MONO" -> FontFamily.Monospace
            else -> FontFamily.SansSerif
        }
    }
    val bodyTextStyle = remember(fontSizeSp, lineHeightMultiplier, activeFontFamily, themeMode) {
        androidx.compose.ui.text.TextStyle(
            color = themeMode.text,
            fontSize = fontSizeSp.sp,
            lineHeight = (fontSizeSp * lineHeightMultiplier).sp,
            fontFamily = activeFontFamily
        )
    }

    // Restore exact scroll position when chapter finishes loading
    LaunchedEffect(novelId, currentChapterNumber, paragraphs.size) {
        if (paragraphs.isNotEmpty()) {
            val saved = GuestStorage.loadReaderScrollPosition(novelId)
            if (saved != null && saved.chapterNumber == currentChapterNumber && (saved.itemIndex > 0 || saved.scrollOffset > 0)) {
                val safeIdx = saved.itemIndex.coerceIn(0, paragraphs.size)
                listState.scrollToItem(safeIdx, saved.scrollOffset)
            }
        }
    }

    // Persist exact scroll position while reading & immediately on close/leave
    LaunchedEffect(novelId, currentChapterNumber, listState) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .debounce(350L)
            .collectLatest { (idx, offset) ->
                if (paragraphs.isNotEmpty()) {
                    GuestStorage.saveReaderScrollPosition(
                        novelId,
                        ReaderScrollPosition(currentChapterNumber, idx, offset)
                    )
                }
            }
    }

    DisposableEffect(novelId, currentChapterNumber, listState) {
        onDispose {
            if (paragraphs.isNotEmpty()) {
                GuestStorage.saveReaderScrollPosition(
                    novelId,
                    ReaderScrollPosition(
                        chapterNumber = currentChapterNumber,
                        itemIndex = listState.firstVisibleItemIndex,
                        scrollOffset = listState.firstVisibleItemScrollOffset
                    )
                )
            }
        }
    }

    // Real-time active chapter & reading progress percentage (tracks current + bridged chapters)
    val visibleChapterState by remember(novelId, currentChapterNumber, isLoadingContent, paragraphs.size, appendedChapters, listState) {
        derivedStateOf {
            val baseNum = currentChapter?.number ?: currentChapterNumber
            val baseTitle = displayChapterTitle
            val info = listState.layoutInfo
            val visible = info.visibleItemsInfo
            if (paragraphs.isEmpty() || info.totalItemsCount <= 0) {
                Triple(baseNum, baseTitle, 0f)
            } else {
                data class ChRange(val num: Int, val title: String, val startIdx: Int, val endIdx: Int)
                val ranges = ArrayList<ChRange>(1 + appendedChapters.size)
                var cursor = 0
                ranges.add(ChRange(baseNum, baseTitle, 0, paragraphs.size))
                cursor = paragraphs.size + 1
                for ((nextCh, nextParas) in appendedChapters) {
                    val s = cursor
                    val e = s + nextParas.size
                    val t = if (wordRules.isEmpty()) nextCh.title else applyWordReplacements(nextCh.title, wordRules)
                    ranges.add(ChRange(nextCh.number, t, s, e))
                    cursor = e + 1
                }
                val firstIdx = listState.firstVisibleItemIndex
                val firstOffset = listState.firstVisibleItemScrollOffset
                val lastVisible = visible.lastOrNull()?.index ?: 0
                val active = ranges.firstOrNull { firstIdx in it.startIdx..it.endIdx } ?: ranges.last()
                val localTotal = active.endIdx - active.startIdx + 1
                val localFirst = (firstIdx - active.startIdx).coerceAtLeast(0)
                val raw = when {
                    firstIdx == active.startIdx && firstOffset == 0 -> 0f
                    lastVisible >= active.endIdx && (active == ranges.last() || firstIdx >= active.startIdx) -> 1f
                    else -> {
                        val maxFirst = (localTotal - visible.size).coerceAtLeast(1)
                        (localFirst.toFloat() / maxFirst.toFloat()).coerceIn(0f, 0.99f)
                    }
                }
                val frac = if (isLoadingContent && active.num == baseNum) raw.coerceAtMost(0.95f) else raw
                Triple(active.num, active.title, frac)
            }
        }
    }
    val visibleChapterNumber = visibleChapterState.first
    val visibleChapterTitle = visibleChapterState.second
    val chapterProgressFraction = visibleChapterState.third
    val chapterProgressPercent = (chapterProgressFraction * 100f).roundToInt().coerceIn(0, 100)

    LaunchedEffect(novelId, visibleChapterNumber) {
        if (visibleChapterNumber != currentChapterNumber) {
            NovelRepository.updateReadingProgress(novelId, visibleChapterNumber, isChapterFinished = false)
        }
    }

    val hasPrev = currentIndex > 0
    val hasNext = currentIndex < chapters.lastIndex || NovelRepository.hasMoreChapters(novelId)

    LaunchedEffect(novelId, visibleChapterNumber, chapterProgressPercent, isLoadingContent, hasNext) {
        val totalCh = (novel?.chapters ?: chapters.size).coerceAtLeast(1)
        if (!isLoadingContent && !hasNext && chapterProgressPercent >= 100 && visibleChapterNumber >= totalCh) {
            NovelRepository.updateReadingProgress(novelId, visibleChapterNumber, isChapterFinished = true)
        }
    }

    val goToNextChapter: () -> Unit = {
        scope.launch {
            if (currentIndex < chapters.lastIndex) {
                currentChapterNumber = chapters[currentIndex + 1].number
            } else if (NovelRepository.hasMoreChapters(novelId)) {
                NovelRepository.loadSakuraChaptersIfNeeded(novelId, loadNextPage = true)
                val updated = NovelRepository.getNovelById(novelId)?.chaptersList.orEmpty()
                if (currentIndex + 1 < updated.size) {
                    currentChapterNumber = updated[currentIndex + 1].number
                }
            }
        }
    }

    val goToPrevChapter: () -> Unit = {
        if (currentIndex > 0) {
            currentChapterNumber = chapters[currentIndex - 1].number
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(themeMode.bg)
    ) {
        // 1. Reader Top Bar (hidden in Fullscreen mode)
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
                IconButton(onClick = onBackClick) {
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

                IconButton(onClick = { showChapterListDialog = true }) {
                    Icon(
                        imageVector = Icons.Default.Menu,
                        contentDescription = "Daftar Chapter",
                        tint = themeMode.text
                    )
                }

                if (currentChapter != null) {
                    val isDl = DownloadManager.isNovelChapterDownloaded(novelId, currentChapter.number)
                    val isDlNow = DownloadManager.isNovelChapterDownloading(novelId, currentChapter.number)
                    Surface(
                        modifier = Modifier
                            .padding(end = 5.dp)
                            .size(32.dp)
                            .clickable {
                                if (!isDl && !isDlNow) {
                                    scope.launch {
                                        DownloadManager.downloadNovelChapter(novelId, currentChapter)
                                    }
                                }
                            },
                        color = themeMode.bg,
                        shape = RoundedCornerShape(8.dp)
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
                        .size(32.dp)
                        .clickable { showWordReplaceDialog = true },
                    color = themeMode.bg,
                    shape = RoundedCornerShape(8.dp)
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
                        .size(32.dp)
                        .clickable { isFullscreen = true },
                    color = themeMode.bg,
                    shape = RoundedCornerShape(8.dp)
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
                        .clickable { showSettingsDialog = true },
                    color = themeMode.bg,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = "Aa",
                        color = themeMode.text,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }
        }

        // Seamless continuous bridge: immediately pre-render next chapter (no scroll wait),
        // then append further chapters as user scrolls
        LaunchedEffect(novelId, currentChapterNumber, isLoadingContent, paragraphs.size, appSettings.autoNextChapterScroll) {
            if (isLoadingContent || paragraphs.isEmpty() || !appSettings.autoNextChapterScroll) return@LaunchedEffect

            suspend fun appendNextChapterIfNeeded() {
                if (isAppendingNext) return
                val lastChNum = appendedChapters.lastOrNull()?.first?.number ?: currentChapterNumber
                val latestChList = NovelRepository.getNovelById(novelId)?.chaptersList ?: chapters
                val lastIdx = latestChList.indexOfFirst { it.number == lastChNum }
                val nextCh = if (lastIdx >= 0) latestChList.getOrNull(lastIdx + 1) else null
                if (nextCh != null && appendedChapters.none { it.first.number == nextCh.number }) {
                    isAppendingNext = true
                    try {
                        val nextText = NovelRepository.loadChapterContent(novelId, nextCh)
                        if (!nextText.isNullOrBlank()) {
                            val nextParas = nextText.split(Regex("""\n+"""))
                                .map { it.trim() }
                                .filter { it.isNotBlank() }
                                .map { if (wordRules.isEmpty()) it else applyWordReplacements(it, wordRules) }
                            if (nextParas.isNotEmpty()) {
                                appendedChapters = appendedChapters + (nextCh to nextParas)
                            }
                        }
                    } finally {
                        isAppendingNext = false
                    }
                }
            }

            if (appendedChapters.isEmpty()) {
                appendNextChapterIfNeeded()
            }

            snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
                .collectLatest { lastVis ->
                    val total = listState.layoutInfo.totalItemsCount
                    if (!isAppendingNext && total > 0 && lastVis >= total - 8) {
                        appendNextChapterIfNeeded()
                    }
                }
        }

        // 2. Reading Body (tap toggles Fullscreen)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { isFullscreen = !isFullscreen })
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
                            text = "Pastikan koneksi internet aktif untuk memuat chapter dari server.",
                            color = themeMode.muted,
                            fontSize = 12.sp
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Button(
                            onClick = { retryKey++ },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MintPrimary,
                                contentColor = Color.Black
                            ),
                            shape = RoundedCornerShape(10.dp)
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
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 22.dp),
                        verticalArrangement = Arrangement.spacedBy((fontSizeSp * 1.35f).coerceAtLeast(22f).dp)
                    ) {
                        // Chapter Title Header
                        item {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = "CHAPTER ${currentChapter?.number ?: currentChapterNumber}",
                                    color = themeMode.accent,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.sp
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
                                Spacer(modifier = Modifier.height(6.dp))
                            }
                        }

                        // Chapter Paragraphs
                        itemsIndexed(
                            items = paragraphs,
                            key = { idx, _ -> "p_$idx" },
                            contentType = { _, p -> if (p.startsWith("[[IMG:")) "img" else "para" }
                        ) { _, paragraph ->
                            ReaderParagraphItem(paragraph = paragraph, bodyTextStyle = bodyTextStyle)
                        }

                        // Seamlessly Bridged Next Chapters
                        appendedChapters.forEach { (nextCh, nextParas) ->
                            item(key = "br_${nextCh.number}") {
                                Column(modifier = Modifier.fillMaxWidth().padding(top = 18.dp)) {
                                    HorizontalDivider(color = themeMode.border, thickness = 1.dp)
                                    Spacer(modifier = Modifier.height(14.dp))
                                    Text(
                                        text = "CHAPTER ${nextCh.number}",
                                        color = themeMode.accent,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.sp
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

        // 3. Reader Bottom Navigation & Progress Bar (hidden in Fullscreen mode)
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
                        .height(3.dp),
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
                        onClick = goToPrevChapter,
                        enabled = hasPrev
                    ) {
                        Text(
                            text = "‹ Prev",
                            color = if (hasPrev) themeMode.text else themeMode.muted,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Surface(
                        modifier = Modifier.clickable { showChapterListDialog = true },
                        color = themeMode.bg,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = "Ch. $visibleChapterNumber / ${novel.chapters} · $chapterProgressPercent%",
                            color = themeMode.text,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }

                    TextButton(
                        onClick = goToNextChapter,
                        enabled = hasNext && !isLoadingChaptersForThis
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

    // Reader Typography & Theme Settings Dialog
    if (showSettingsDialog) {
        AlertDialog(
            onDismissRequest = { showSettingsDialog = false },
            containerColor = CardDark,
            title = {
                Text(
                    text = "Pengaturan Baca",
                    color = TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    // Theme Mode
                    Column {
                        Text("Tema Latar", color = TextSecondary, fontSize = 12.sp)
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ReaderThemeMode.entries.forEach { mode ->
                                val selected = mode == themeMode
                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable { themeMode = mode },
                                    color = mode.bg,
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(
                                        width = if (selected) 2.dp else 1.dp,
                                        color = if (selected) MintPrimary else CardBorder
                                    )
                                ) {
                                    Box(
                                        modifier = Modifier.padding(vertical = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = mode.label,
                                            color = mode.text,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Font Size
                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Ukuran Huruf", color = TextSecondary, fontSize = 12.sp)
                            Text("${fontSizeSp}sp", color = CyanAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { if (fontSizeSp > 13) fontSizeSp-- },
                                color = InputBg,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, CardBorder)
                            ) {
                                Box(
                                    modifier = Modifier.padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("A -", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                }
                            }
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { if (fontSizeSp < 24) fontSizeSp++ },
                                color = InputBg,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, CardBorder)
                            ) {
                                Box(
                                    modifier = Modifier.padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("A +", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                }
                            }
                        }
                    }

                    // Font Family
                    Column {
                        Text("Jenis Huruf", color = TextSecondary, fontSize = 12.sp)
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(false to "Sans-Serif", true to "Serif").forEach { (isSerif, label) ->
                                val selected = useSerifFont == isSerif
                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable { useSerifFont = isSerif },
                                    color = if (selected) MintPrimary else InputBg,
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier.padding(vertical = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = label,
                                            color = if (selected) Color.Black else TextPrimary,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = if (isSerif) FontFamily.Serif else FontFamily.SansSerif
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Line Spacing
                    Column {
                        Text("Spasi Baris", color = TextSecondary, fontSize = 12.sp)
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(1.5f to "Rapat", 1.7f to "Normal", 2.0f to "Lega").forEach { (mult, label) ->
                                val selected = lineHeightMultiplier == mult
                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable { lineHeightMultiplier = mult },
                                    color = if (selected) MintPrimary else InputBg,
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier.padding(vertical = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = label,
                                            color = if (selected) Color.Black else TextPrimary,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSettingsDialog = false }) {
                    Text("Selesai", color = MintPrimary, fontWeight = FontWeight.Bold)
                }
            }
        )
    }

    // Chapter Switcher Dialog inside Reader
    if (showChapterListDialog) {
        var chapterQuery by remember { mutableStateOf("") }
        val filteredChapters = remember(chapters, chapterQuery) {
            val q = chapterQuery.trim()
            if (q.isBlank()) chapters
            else chapters.filter {
                it.title.contains(q, ignoreCase = true) ||
                    it.number.toString().contains(q)
            }
        }
        AlertDialog(
            onDismissRequest = { showChapterListDialog = false },
            containerColor = CardDark,
            title = {
                Text(
                    text = "Daftar Chapter (${chapters.size} / ${novel.chapters})",
                    color = TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = chapterQuery,
                        onValueChange = { chapterQuery = it },
                        placeholder = {
                            Text(
                                text = "Cari nomor/judul chapter...",
                                color = TextMuted,
                                fontSize = 12.sp
                            )
                        },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = InputBg,
                            unfocusedContainerColor = InputBg,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary,
                            focusedBorderColor = MintPrimary,
                            unfocusedBorderColor = Color.Transparent
                        ),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (filteredChapters.isEmpty()) {
                            item {
                                Text(
                                    text = "Chapter tidak ditemukan.",
                                    color = TextMuted,
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(vertical = 12.dp)
                                )
                            }
                        } else {
                            itemsIndexed(filteredChapters, key = { _, ch -> ch.number }) { _, ch ->
                                val isCurrent = ch.number == currentChapter?.number
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            currentChapterNumber = ch.number
                                            showChapterListDialog = false
                                        },
                                    color = if (isCurrent) MintPrimary.copy(alpha = 0.16f) else InputBg,
                                    shape = RoundedCornerShape(8.dp),
                                    border = if (isCurrent) BorderStroke(1.dp, MintPrimary) else null
                                ) {
                                    Text(
                                        text = ch.title,
                                        color = if (isCurrent) MintPrimary else TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                                    )
                                }
                            }
                        }
                        if (chapterQuery.isBlank() && NovelRepository.hasMoreChapters(novelId)) {
                            item {
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            scope.launch {
                                                NovelRepository.loadSakuraChaptersIfNeeded(novelId, loadNextPage = true)
                                            }
                                        },
                                    color = ButtonDarkBg,
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier.padding(vertical = 10.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = if (isLoadingChaptersForThis) "Memuat chapter..." else "Muat Chapter Berikutnya ›",
                                            color = CyanAccent,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showChapterListDialog = false }) {
                    Text("Tutup", color = CyanAccent)
                }
            }
        )
    }

    // Per-Novel Custom Word Replacement Dialog ("Ganti Kata" - scoped strictly to this novelId)
    if (showWordReplaceDialog) {
        var fromWord by remember { mutableStateOf("") }
        var toWord by remember { mutableStateOf("") }
        var wholeWordOnly by remember { mutableStateOf(true) }

        AlertDialog(
            onDismissRequest = { showWordReplaceDialog = false },
            containerColor = CardDark,
            title = {
                Column {
                    Text(
                        text = "Ganti Kata",
                        color = TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Hanya berlaku untuk '${novel.title}', tidak mengubah novel lain.",
                        color = TextSecondary,
                        fontSize = 11.sp
                    )
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = fromWord,
                        onValueChange = { fromWord = it },
                        placeholder = { Text("Kata asli", color = TextMuted, fontSize = 12.sp) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = InputBg,
                            unfocusedContainerColor = InputBg,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary,
                            focusedBorderColor = Color.Transparent,
                            unfocusedBorderColor = Color.Transparent
                        ),
                        shape = RoundedCornerShape(10.dp),
                        singleLine = true
                    )

                    OutlinedTextField(
                        value = toWord,
                        onValueChange = { toWord = it },
                        placeholder = { Text("Ganti menjadi", color = TextMuted, fontSize = 12.sp) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = InputBg,
                            unfocusedContainerColor = InputBg,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary,
                            focusedBorderColor = Color.Transparent,
                            unfocusedBorderColor = Color.Transparent
                        ),
                        shape = RoundedCornerShape(10.dp),
                        singleLine = true
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { wholeWordOnly = !wholeWordOnly },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Cocokkan kata utuh saja",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                        Switch(
                            checked = wholeWordOnly,
                            onCheckedChange = { wholeWordOnly = it },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.Black,
                                checkedTrackColor = MintPrimary
                            )
                        )
                    }

                    Button(
                        onClick = {
                            val cleanFrom = fromWord.trim()
                            val cleanTo = toWord.trim()
                            if (cleanFrom.isNotEmpty() && cleanTo.isNotEmpty()) {
                                val updated = wordRules.filterNot { it.from.equals(cleanFrom, ignoreCase = true) } +
                                    WordReplaceRule(from = cleanFrom, to = cleanTo, wholeWord = wholeWordOnly)
                                wordRules = updated
                                GuestStorage.saveWordReplacements(novelId, updated)
                                fromWord = ""
                                toWord = ""
                            }
                        },
                        enabled = fromWord.isNotBlank() && toWord.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MintPrimary,
                            contentColor = Color.Black,
                            disabledContainerColor = ButtonDarkBg,
                            disabledContentColor = TextMuted
                        ),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("Tambah Aturan", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }

                    if (wordRules.isNotEmpty()) {
                        HorizontalDivider(color = DividerDark, thickness = 0.5.dp)
                        Text(
                            text = "Aturan Aktif (${wordRules.size})",
                            color = TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 150.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            itemsIndexed(wordRules) { index, rule ->
                                Surface(
                                    color = InputBg,
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "\"${rule.from}\" → \"${rule.to}\"",
                                            color = TextPrimary,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        IconButton(
                                            onClick = {
                                                val updated = wordRules.filterIndexed { i, _ -> i != index }
                                                wordRules = updated
                                                GuestStorage.saveWordReplacements(novelId, updated)
                                            },
                                            modifier = Modifier.size(24.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "Hapus",
                                                tint = TextMuted,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showWordReplaceDialog = false }) {
                    Text("Selesai", color = MintPrimary, fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}

private fun applyWordReplacements(text: String, rules: List<WordReplaceRule>): String {
    var result = text
    for (rule in rules) {
        if (rule.from.isBlank()) continue
        val escaped = Regex.escape(rule.from)
        val pattern = if (rule.wholeWord) {
            Regex("\\b$escaped\\b", RegexOption.IGNORE_CASE)
        } else {
            Regex(escaped, RegexOption.IGNORE_CASE)
        }
        result = pattern.replace(result) { match ->
            val matched = match.value
            when {
                matched.all { !it.isLetter() || it.isUpperCase() } && matched.any { it.isLetter() } ->
                    rule.to.uppercase()
                matched.firstOrNull()?.isUpperCase() == true ->
                    rule.to.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
                else -> rule.to
            }
        }
    }
    return result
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
                    .clip(RoundedCornerShape(8.dp)),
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
