package com.literate.novel.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.literate.novel.data.ChapterItem
import com.literate.novel.data.GuestStorage
import com.literate.novel.data.NovelRepository
import com.literate.novel.data.ReaderPrefs
import com.literate.novel.data.SakuraNovelApi
import com.literate.novel.ui.theme.*
import kotlinx.coroutines.launch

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
        surface = Color(0xFF111119),
        border = Color(0xFF22212E),
        text = Color(0xFFE5E7EB),
        muted = Color(0xFF9CA3AF),
        accent = MintPrimary
    ),
    SEPIA(
        label = "Sepia",
        bg = Color(0xFFF5ECD7),
        surface = Color(0xFFEADDC2),
        border = Color(0xFFD6C5A3),
        text = Color(0xFF3B2F2F),
        muted = Color(0xFF6B5A4C),
        accent = Color(0xFF0F766E)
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
    BackHandler(onBack = onBackClick)

    val novel = NovelRepository.getNovelById(novelId) ?: NovelRepository.novels.first()
    val chapters = novel.chaptersList

    var currentChapterNumber by remember(novelId, initialChapterNumber) {
        mutableStateOf(initialChapterNumber.coerceAtLeast(1))
    }
    var chapterText by remember { mutableStateOf<String?>(null) }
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

    // Fresh scroll state per chapter (avoids calling scrollToItem while LazyColumn is unattached!)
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
            val needsSakuraList = wpSeriId != null &&
                latestNovel?.chaptersList.orEmpty().none { it.postId != null }

            if (needsSakuraList) {
                NovelRepository.loadSakuraChaptersIfNeeded(novelId)
                latestNovel = NovelRepository.getNovelById(novelId)
            }

            val latestChapters = latestNovel?.chaptersList.orEmpty()
            var targetCh = latestChapters.find { it.number == currentChapterNumber }
                ?: if (currentChapterNumber == 1) latestChapters.firstOrNull() else null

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

            val loaded = NovelRepository.loadChapterContent(novelId, resolvedCh)
            if (!loaded.isNullOrBlank()) {
                chapterText = loaded
                loadError = false
                NovelRepository.updateReadingProgress(novelId, resolvedCh.number)

                // Pre-fetch next chapter in background for instant navigation
                val idx = latestChapters.indexOfFirst { it.number == resolvedCh.number }
                val nextCh = if (idx >= 0) latestChapters.getOrNull(idx + 1) else null
                if (nextCh?.postId != null) {
                    scope.launch {
                        try {
                            SakuraNovelApi.fetchChapterContent(nextCh.postId)
                        } catch (_: Exception) {
                        }
                    }
                }
            } else {
                chapterText = null
                loadError = true
            }
        } catch (_: Exception) {
            chapterText = null
            loadError = true
        } finally {
            isLoadingContent = false
        }
    }

    val paragraphs = remember(chapterText) {
        chapterText
            ?.split("\n\n")
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            ?: emptyList()
    }

    val hasPrev = currentIndex > 0
    val hasNext = currentIndex < chapters.lastIndex || NovelRepository.hasMoreChapters(novelId)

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
        // 1. Reader Top Bar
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
                        text = currentChapter?.title ?: "Chapter $currentChapterNumber",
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

                Surface(
                    modifier = Modifier
                        .padding(end = 6.dp)
                        .clickable { showSettingsDialog = true },
                    color = themeMode.bg,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, themeMode.border)
                ) {
                    Text(
                        text = "Aa",
                        color = themeMode.accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }

        // 2. Reading Body
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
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
                        verticalArrangement = Arrangement.spacedBy(14.dp)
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
                                    text = currentChapter?.title ?: "Chapter $currentChapterNumber",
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
                        items(paragraphs) { paragraph ->
                            Text(
                                text = paragraph,
                                color = themeMode.text,
                                fontSize = fontSizeSp.sp,
                                lineHeight = (fontSizeSp * lineHeightMultiplier).sp,
                                fontFamily = if (useSerifFont) FontFamily.Serif else FontFamily.SansSerif
                            )
                        }

                        // End-of-chapter Navigation Card
                        item {
                            Spacer(modifier = Modifier.height(16.dp))
                            HorizontalDivider(color = themeMode.border, thickness = 1.dp)
                            Spacer(modifier = Modifier.height(16.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedButton(
                                    onClick = goToPrevChapter,
                                    enabled = hasPrev,
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, themeMode.border)
                                ) {
                                    Text(
                                        text = "‹ Sebelumnya",
                                        color = if (hasPrev) themeMode.text else themeMode.muted,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                Button(
                                    onClick = goToNextChapter,
                                    enabled = hasNext && !isLoadingChaptersForThis,
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MintPrimary,
                                        contentColor = Color.Black,
                                        disabledContainerColor = themeMode.surface,
                                        disabledContentColor = themeMode.muted
                                    ),
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Text(
                                        text = if (isLoadingChaptersForThis) "Memuat..." else "Selanjutnya ›",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(24.dp))
                        }
                    }
                }
            }
        }

        // 3. Reader Bottom Navigation Bar
        Surface(
            color = themeMode.surface,
            border = BorderStroke(1.dp, themeMode.border),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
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
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, themeMode.border)
                ) {
                    Text(
                        text = "Ch. ${currentChapter?.number ?: currentChapterNumber} / ${novel.chapters}",
                        color = themeMode.accent,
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
                        color = if (hasNext) themeMode.accent else themeMode.muted,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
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
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(chapters) { _, ch ->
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
                    if (NovelRepository.hasMoreChapters(novelId)) {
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
            },
            confirmButton = {
                TextButton(onClick = { showChapterListDialog = false }) {
                    Text("Tutup", color = CyanAccent)
                }
            }
        )
    }
}
