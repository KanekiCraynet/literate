package com.literate.novel.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.literate.novel.data.NovelRepository
import com.literate.novel.data.ProfileMusicPlayer
import com.literate.novel.data.ProfileMusicTrack
import com.literate.novel.data.YouTubeMusicApi
import com.literate.novel.ui.theme.*
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileMusicPickerSheet(
    onDismiss: () -> Unit,
    onSelectTrack: (ProfileMusicTrack) -> Unit,
    onShowMessage: (String) -> Unit = {}
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var searchQuery by remember { mutableStateOf("") }
    var selectedTab by remember { mutableIntStateOf(0) } // 0: Untuk Anda, 1: Sedang Tren, 2: Tersimpan
    var tracks by remember { mutableStateOf<List<ProfileMusicTrack>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }

    val savedTracks = NovelRepository.savedMusicTracks

    LaunchedEffect(selectedTab, searchQuery) {
        if (searchQuery.isNotBlank()) {
            isLoading = true
            delay(350)
            tracks = YouTubeMusicApi.searchSongs(searchQuery)
            isLoading = false
        } else {
            when (selectedTab) {
                0 -> {
                    isLoading = true
                    tracks = YouTubeMusicApi.getForYouSongs()
                    isLoading = false
                }
                1 -> {
                    isLoading = true
                    tracks = YouTubeMusicApi.getTrendingSongs()
                    isLoading = false
                }
                else -> {
                    isLoading = false
                    tracks = savedTracks
                }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            ProfileMusicPlayer.stop()
            onDismiss()
        },
        sheetState = sheetState,
        containerColor = BgDark,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(vertical = 10.dp)
                    .width(42.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(DividerDark)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.86f)
                .padding(horizontal = 16.dp)
        ) {
            // Clean Header (no subtitle, no YT Music badge)
            Text(
                text = "Pilih Musik Profil",
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(14.dp))

            // Search Bar
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = CardDark,
                border = BorderStroke(1.dp, DividerDark)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(19.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Box(modifier = Modifier.weight(1f)) {
                        if (searchQuery.isEmpty()) {
                            Text(
                                text = "Cari judul lagu atau artis...",
                                color = TextMuted,
                                fontSize = 14.sp
                            )
                        }
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
                            cursorBrush = SolidColor(Color.White),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (searchQuery.isNotEmpty()) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Hapus",
                            tint = TextSecondary,
                            modifier = Modifier
                                .size(18.dp)
                                .clickable { searchQuery = "" }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Segmented Filter Tabs
            if (searchQuery.isBlank()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = CardDark
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val tabs = listOf("Untuk Anda", "Sedang Tren", "Tersimpan")
                        tabs.forEachIndexed { idx, label ->
                            val active = selectedTab == idx
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { selectedTab = idx },
                                shape = RoundedCornerShape(9.dp),
                                color = if (active) Color.White else Color.Transparent
                            ) {
                                Text(
                                    text = label,
                                    color = if (active) Color.Black else TextSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    modifier = Modifier.padding(vertical = 8.dp),
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }

            val displayList = if (searchQuery.isBlank() && selectedTab == 2) savedTracks else tracks

            LaunchedEffect(displayList.firstOrNull()?.videoId) {
                val first = displayList.firstOrNull()
                if (first != null && !ProfileMusicPlayer.isPlaying && !ProfileMusicPlayer.isLoading) {
                    ProfileMusicPlayer.preload(first)
                }
            }

            when {
                isLoading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = Color.White, modifier = Modifier.size(28.dp))
                    }
                }
                displayList.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (selectedTab == 2 && searchQuery.isBlank()) {
                                "Belum ada musik tersimpan."
                            } else {
                                "Tidak ada lagu ditemukan."
                            },
                            color = TextSecondary,
                            fontSize = 13.sp
                        )
                    }
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 20.dp)
                    ) {
                        items(displayList, key = { it.videoId }) { track ->
                            val isSaved = savedTracks.any { it.videoId == track.videoId }
                            val isThisPlaying = ProfileMusicPlayer.currentVideoId == track.videoId &&
                                (ProfileMusicPlayer.isPlaying || ProfileMusicPlayer.isLoading)

                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        ProfileMusicPlayer.play30s(track, track.startSeconds, onShowMessage)
                                        onSelectTrack(track)
                                    },
                                shape = RoundedCornerShape(12.dp),
                                color = CardDark,
                                border = BorderStroke(
                                    1.dp,
                                    if (isThisPlaying) Color.White.copy(alpha = 0.7f) else DividerDark.copy(alpha = 0.5f)
                                )
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(CardDarkSecondary)
                                            .clickable {
                                                ProfileMusicPlayer.togglePlay30s(track, 0, onShowMessage)
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (track.thumbnailUrl.isNotBlank()) {
                                            NetworkImage(
                                                url = track.thumbnailUrl,
                                                contentDescription = track.title,
                                                modifier = Modifier.fillMaxSize(),
                                                contentScale = ContentScale.Crop,
                                                showPlaceholderText = false,
                                                fallbackTitle = track.title
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .background(if (isThisPlaying) Color(0x88000000) else Color(0x33000000)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            when {
                                                isThisPlaying && ProfileMusicPlayer.isLoading -> CircularProgressIndicator(
                                                    color = Color.White,
                                                    strokeWidth = 2.dp,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                                isThisPlaying -> Box(
                                                    modifier = Modifier
                                                        .size(12.dp)
                                                        .background(Color.White, RoundedCornerShape(2.dp))
                                                )
                                                else -> Icon(
                                                    imageVector = Icons.Default.PlayArrow,
                                                    contentDescription = "Pratinjau",
                                                    tint = Color.White.copy(alpha = 0.85f),
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            }
                                        }
                                    }

                                    Spacer(modifier = Modifier.width(12.dp))

                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = track.title,
                                            color = TextPrimary,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = "${track.artist} • ${track.durationText}",
                                            color = TextSecondary,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }

                                    IconButton(
                                        onClick = {
                                            val nowSaved = NovelRepository.toggleSavedMusicTrack(track)
                                            onShowMessage(if (nowSaved) "Disimpan ke Tersimpan" else "Dihapus dari Tersimpan")
                                        }
                                    ) {
                                        BookmarkGlyph(
                                            filled = isSaved,
                                            color = if (isSaved) Color.White else TextSecondary,
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileMusicTrimmerSheet(
    track: ProfileMusicTrack,
    onDismiss: () -> Unit,
    onConfirm: (ProfileMusicTrack) -> Unit,
    onShowMessage: (String) -> Unit = {}
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var startSeconds by remember(track.videoId) { mutableIntStateOf(track.startSeconds) }
    val maxStart = (track.durationSeconds - 30).coerceAtLeast(0)
    val startFraction = if (maxStart > 0) (startSeconds.toFloat() / maxStart.toFloat()).coerceIn(0f, 1f) else 0f

    val isPlaying = ProfileMusicPlayer.currentVideoId == track.videoId && ProfileMusicPlayer.isPlaying
    val isLoading = ProfileMusicPlayer.currentVideoId == track.videoId && ProfileMusicPlayer.isLoading

    LaunchedEffect(track.videoId) {
        if (ProfileMusicPlayer.currentVideoId != track.videoId ||
            (!ProfileMusicPlayer.isPlaying && !ProfileMusicPlayer.isLoading)
        ) {
            ProfileMusicPlayer.play30s(track, startSeconds, onShowMessage)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            ProfileMusicPlayer.stop()
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            ProfileMusicPlayer.stop()
            onDismiss()
        },
        sheetState = sheetState,
        containerColor = BgDark,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(vertical = 10.dp)
                    .width(42.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(DividerDark)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top bar: Back (←), Title, "Pasang" Mint Pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = {
                        ProfileMusicPlayer.stop()
                        onDismiss()
                    }
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Kembali",
                        tint = TextPrimary
                    )
                }

                Text(
                    text = "Atur Bagian Lagu",
                    color = TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )

                Button(
                    onClick = {
                        ProfileMusicPlayer.stop()
                        onConfirm(track.copy(startSeconds = startSeconds))
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color.Black
                    ),
                    shape = RoundedCornerShape(50),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                    modifier = Modifier.height(34.dp)
                ) {
                    Text("Pasang", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Horizontal Song Card (Literate style)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = CardDark,
                border = BorderStroke(1.dp, DividerDark)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(CardDarkSecondary)
                    ) {
                        if (track.thumbnailUrl.isNotBlank()) {
                            NetworkImage(
                                url = track.thumbnailUrl,
                                contentDescription = track.title,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop,
                                showPlaceholderText = false,
                                fallbackTitle = track.title
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track.title,
                            color = TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = track.artist,
                            color = TextSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = CardDarkSecondary
                    ) {
                        Text(
                            text = "${formatSeconds(startSeconds)} – ${formatSeconds((startSeconds + 30).coerceAtMost(track.durationSeconds))}",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Controls row: hint aligned left + Play/Stop button on right
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Geser gelombang untuk memilih bagian",
                    color = TextSecondary,
                    fontSize = 12.sp
                )

                Surface(
                    modifier = Modifier
                        .size(38.dp)
                        .clickable {
                            ProfileMusicPlayer.togglePlay30s(track, startSeconds, onShowMessage)
                        },
                    shape = CircleShape,
                    color = Color.White
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        when {
                            isLoading -> CircularProgressIndicator(
                                color = Color.Black,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp)
                            )
                            isPlaying -> Box(
                                modifier = Modifier
                                    .size(11.dp)
                                    .background(Color.Black, RoundedCornerShape(2.dp))
                            )
                            else -> Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = "Putar",
                                tint = Color.Black,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Interactive Accurate Waveform Spectrum
            val liveDuration = if (ProfileMusicPlayer.currentVideoId == track.videoId && ProfileMusicPlayer.actualDurationSeconds > 30) {
                ProfileMusicPlayer.actualDurationSeconds
            } else {
                track.durationSeconds
            }
            val totalSec = liveDuration.coerceAtLeast(30)
            val dynamicMaxStart = (totalSec - 30).coerceAtLeast(0)
            val windowFraction = (30f / totalSec.toFloat()).coerceIn(0.10f, 1f)
            val barHeights = remember(track.videoId) {
                val seed = (track.videoId.hashCode() and 0x7FFFFFFF).toFloat()
                List(48) { idx ->
                    val t = idx / 47f
                    // Realistic song energy envelope: intro -> verse -> chorus -> bridge -> chorus -> outro
                    val envelope = when {
                        t < 0.12f -> 0.32f + (t / 0.12f) * 0.28f
                        t < 0.28f -> 0.55f
                        t < 0.48f -> 0.88f
                        t < 0.62f -> 0.50f
                        t < 0.86f -> 0.94f
                        else -> 0.94f - ((t - 0.86f) / 0.14f) * 0.62f
                    }
                    val detail = kotlin.math.abs(
                        kotlin.math.sin((idx * 0.95 + seed * 0.01)).toFloat() * 0.6f +
                            kotlin.math.cos((idx * 1.7 + seed * 0.02)).toFloat() * 0.4f
                    )
                    (envelope * (0.55f + 0.45f * detail)).coerceIn(0.18f, 0.98f)
                }
            }
            val pulseTransition = rememberInfiniteTransition(label = "SpectrumPulse")
            val pulsePhase by pulseTransition.animateFloat(
                initialValue = 0f,
                targetValue = (2f * kotlin.math.PI).toFloat(),
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 900, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart
                ),
                label = "PulsePhase"
            )
            var dragFraction by remember(track.videoId) { mutableFloatStateOf(startFraction) }
            val latestStartSeconds by rememberUpdatedState(startSeconds)

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(72.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(CardDark)
                    .padding(horizontal = 6.dp)
                    .pointerInput(track.videoId, dynamicMaxStart, windowFraction) {
                        detectHorizontalDragGestures(
                            onDragEnd = {
                                ProfileMusicPlayer.seekOrPlay30s(track, latestStartSeconds, onShowMessage)
                            },
                            onDragCancel = {
                                ProfileMusicPlayer.seekOrPlay30s(track, latestStartSeconds, onShowMessage)
                            }
                        ) { change, dragAmount ->
                            change.consume()
                            val usableWidth = (size.width.toFloat() * (1f - windowFraction)).coerceAtLeast(1f)
                            dragFraction = (dragFraction + dragAmount / usableWidth).coerceIn(0f, 1f)
                            startSeconds = kotlin.math.round(dragFraction * dynamicMaxStart).toInt().coerceIn(0, dynamicMaxStart)
                        }
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height
                    val windowW = w * windowFraction
                    val windowLeft = (w - windowW) * dragFraction
                    val playX = windowLeft + windowW * ProfileMusicPlayer.progressFraction.coerceIn(0.01f, 0.99f)
                    val barCount = barHeights.size
                    val step = w / barCount
                    val barW = step * 0.46f

                    for (i in 0 until barCount) {
                        val cx = i * step + step * 0.5f
                        val inWindow = cx in windowLeft..(windowLeft + windowW)
                        val liveBoost = if (isPlaying && inWindow) {
                            1f + 0.18f * kotlin.math.sin(pulsePhase + i * 0.7f)
                        } else 1f
                        val bh = (h * 0.66f * barHeights[i] * liveBoost).coerceIn(4.dp.toPx(), h * 0.78f)
                        val top = (h - bh) / 2f
                        val barColor = when {
                            inWindow && cx <= playX -> Color.White
                            inWindow -> Color(0xFF9CA3AF)
                            else -> Color(0xFF3A3F4B)
                        }
                        drawRoundRect(
                            color = barColor,
                            topLeft = Offset(cx - barW / 2f, top),
                            size = Size(barW, bh),
                            cornerRadius = CornerRadius(barW / 2f, barW / 2f)
                        )
                    }

                    // Start needle (jarum penanda titik awal 30s)
                    val needleTop = 6.dp.toPx()
                    val needleBottom = h - 4.dp.toPx()
                    drawLine(
                        color = Color.White,
                        start = Offset(windowLeft, needleTop),
                        end = Offset(windowLeft, needleBottom),
                        strokeWidth = 2.2.dp.toPx()
                    )
                    drawCircle(
                        color = Color.White,
                        radius = 4.dp.toPx(),
                        center = Offset(windowLeft, needleTop)
                    )

                    // Playhead needle while playing
                    if (isPlaying) {
                        drawLine(
                            color = Color.White.copy(alpha = 0.85f),
                            start = Offset(playX, 11.dp.toPx()),
                            end = Offset(playX, h - 11.dp.toPx()),
                            strokeWidth = 1.5.dp.toPx()
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("0:00", color = TextMuted, fontSize = 11.sp)
                Text(formatSeconds(totalSec), color = TextMuted, fontSize = 11.sp)
            }
        }
    }
}

private fun formatSeconds(sec: Int): String {
    val s = sec.coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

@Composable
private fun BookmarkGlyph(
    filled: Boolean,
    color: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.22f, h * 0.12f)
            lineTo(w * 0.78f, h * 0.12f)
            lineTo(w * 0.78f, h * 0.88f)
            lineTo(w * 0.50f, h * 0.68f)
            lineTo(w * 0.22f, h * 0.88f)
            close()
        }
        if (filled) {
            drawPath(path = path, color = color)
        } else {
            drawPath(path = path, color = color, style = Stroke(width = w * 0.10f))
        }
    }
}
