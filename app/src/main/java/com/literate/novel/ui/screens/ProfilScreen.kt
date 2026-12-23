package com.literate.novel.ui.screens

import kotlinx.coroutines.launch
import android.content.Intent
import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.literate.novel.data.BookshelfType
import com.literate.novel.data.ComicItem
import com.literate.novel.data.CrashReporter
import com.literate.novel.data.DownloadManager
import com.literate.novel.data.LyricLine
import com.literate.novel.data.Novel
import com.literate.novel.data.ProfileMusicPlayer
import com.literate.novel.data.ProfileMusicTrack
import com.literate.novel.ui.components.CollectionGridItem
import com.literate.novel.ui.components.ManageCollectionToolbar
import com.literate.novel.ui.components.ManageableCollectionGrid
import com.literate.novel.ui.components.NetworkImage
import com.literate.novel.ui.components.ProfileMusicPickerSheet
import com.literate.novel.ui.components.ProfileMusicTrimmerSheet
import com.literate.novel.ui.components.SectionHeader
import com.literate.novel.ui.theme.*
import com.literate.novel.ui.viewmodel.ProfilViewModel
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ProfilScreen(
    isActiveTab: Boolean = true,
    onNavigateToAccountInfo: () -> Unit = {},
    onNavigateToNotification: () -> Unit = {},
    onNavigateToPrivacy: () -> Unit = {},
    onNavigateToHelp: () -> Unit = {},
    onNovelClick: (String) -> Unit = {},
    onComicClick: (String) -> Unit = {},
    onGenreClick: (String) -> Unit = {},
    onEditReviewClick: () -> Unit = {},
    onSignInClick: () -> Unit = {},
    onSignUpClick: () -> Unit = {},
    onShowMessage: (String) -> Unit = {}
) {
    val viewModel: ProfilViewModel = viewModel()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(isActiveTab) {
        viewModel.onActiveTabChange(isActiveTab)
    }
    DisposableEffect(Unit) {
        onDispose { viewModel.onLeave() }
    }
    val data = uiState.data
    if (!data.isLoggedIn) {
        GuestProfilePrompt(
            isSyncingAuthProfile = data.isSyncingAuthProfile,
            onSignInClick = onSignInClick,
            onSignUpClick = onSignUpClick
        )
        return
    }
    val profile = data.profile
    val avatarImagePath = data.avatarImagePath
    val bannerImagePath = data.bannerImagePath
    val avatarBitmap = produceState<androidx.compose.ui.graphics.ImageBitmap?>(initialValue = null, avatarImagePath) {
        value = if (avatarImagePath.isNotBlank()) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.literate.novel.ui.components.decodeLocalImageDownsampled(avatarImagePath, 256)
            }
        } else null
    }.value
    val bannerBitmap = produceState<androidx.compose.ui.graphics.ImageBitmap?>(initialValue = null, bannerImagePath) {
        value = if (bannerImagePath.isNotBlank()) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.literate.novel.ui.components.decodeLocalImageDownsampled(bannerImagePath, 720)
            }
        } else null
    }.value
    val profileMusic = data.profileMusic
    val showMusicPicker = uiState.showMusicPicker
    val trimmingTrack = uiState.trimmingTrack
    val isManagingCollection = uiState.isManagingCollection
    val selectedCollectionKeys = uiState.selectedCollectionKeys
    val collectionOrderKeys = viewModel.collectionOrderKeys
    val isDraggingCollection = uiState.isDraggingCollection
    val collectionNovels = data.collectionNovels
    val collectionComics = data.collectionComics
    val comicProgressIds = data.comicProgressIds
    val collectionItemMap = data.collectionItemMap
    val orderedCollectionKeys = uiState.orderedCollectionKeys(collectionOrderKeys)
    val allCollectionSelected = orderedCollectionKeys.isNotEmpty() &&
        orderedCollectionKeys.all { it in selectedCollectionKeys }

    LazyColumn(
        userScrollEnabled = !isDraggingCollection,
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
    ) {

        item {
            Box(modifier = Modifier.fillMaxWidth()) {

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(132.dp)
                ) {
                    if (bannerBitmap != null) {
                        Image(
                            bitmap = bannerBitmap,
                            contentDescription = "Banner profil",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color(data.bannerColor))
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        Color(0x18000000),
                                        BgDark.copy(alpha = 0.65f)
                                    )
                                )
                            )
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 96.dp, start = 16.dp, end = 16.dp),
                    horizontalAlignment = Alignment.Start
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top
                    ) {
                        Surface(
                            modifier = Modifier
                                .size(84.dp)
                                .border(3.dp, BgDark, CircleShape)
                                .semantics(mergeDescendants = true) {
                                    role = Role.Button
                                    contentDescription = "Edit profil"
                                }
                                .clickable(onClick = onNavigateToAccountInfo),
                            shape = CircleShape,
                            color = Color(data.avatarColor)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                if (avatarBitmap != null) {
                                    Image(
                                        bitmap = avatarBitmap,
                                        contentDescription = "Foto profil",
                                        modifier = Modifier.fillMaxSize(),
                                        contentScale = ContentScale.Crop
                                    )
                                } else {
                                    Text(
                                        text = data.avatarText,
                                        color = if (data.avatarText == "[ Foto ]") TextSecondary else Color.White,
                                        fontSize = if (data.avatarText == "[ Foto ]") 12.sp else 24.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.width(16.dp))

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(top = 42.dp)
                        ) {
                            Text(
                                text = profile.name,
                                color = TextPrimary,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = profile.username,
                                color = TextMuted.copy(alpha = 0.85f),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    val totalCollectionCount = orderedCollectionKeys.size
                    val totalReadingCount = collectionNovels.count {
                        it.bookshelf == BookshelfType.CURRENTLY_READING ||
                            (it.bookshelf == null && it.readingProgress != null)
                    } + collectionComics.count {
                        val shelf = data.comicShelves[it.id]
                        shelf == BookshelfType.CURRENTLY_READING ||
                            (shelf == null && it.id in comicProgressIds)
                    }
                    val totalFinishedCount = collectionNovels.count { it.bookshelf == BookshelfType.READ } +
                        collectionComics.count { data.comicShelves[it.id] == BookshelfType.READ }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StatColumn(
                            number = "$totalCollectionCount",
                            label = "Koleksi",
                            modifier = Modifier.weight(1f)
                        )
                        Box(modifier = Modifier.width(1.dp).height(24.dp).background(DividerDark))
                        StatColumn(
                            number = "$totalReadingCount",
                            label = "Dibaca",
                            modifier = Modifier.weight(1f)
                        )
                        Box(modifier = Modifier.width(1.dp).height(24.dp).background(DividerDark))
                        StatColumn(
                            number = "$totalFinishedCount",
                            label = "Selesai",
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Text(
                        text = profile.bio,
                        color = Color(0xFFD4D4D8),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        textAlign = TextAlign.Start
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    if (profileMusic != null) {
                        val isPlayingThis = ProfileMusicPlayer.currentVideoId == profileMusic.videoId &&
                            ProfileMusicPlayer.isPlaying
                        val isLoadingThis = ProfileMusicPlayer.currentVideoId == profileMusic.videoId &&
                            ProfileMusicPlayer.isLoading
                        val lyrics = uiState.lyrics
                        val trackBpm = uiState.trackBpm
                        val targetLyricPos = if (isPlayingThis) {
                            ProfileMusicPlayer.effectiveLyricPositionMs / 1000f
                        } else {
                            (profileMusic.lyricOffsetMs.takeIf { it > 0L } ?: (profileMusic.startSeconds * 1000L)) / 1000f
                        }
                        val activeLyric = remember(lyrics, targetLyricPos) {
                            if (lyrics.isEmpty()) {
                                ""
                            } else {
                                lyrics.lastOrNull { it.timeSec <= targetLyricPos + 0.3f }?.text
                                    ?: lyrics.firstOrNull()?.text.orEmpty()
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // No clickable on the surface itself:
                            // the play/pause button inside must
                            // stay a separate accessible control
                            // from the picker action on the label.
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = CardDark,
                                border = androidx.compose.foundation.BorderStroke(
                                    width = 1.dp,
                                    color = if (isPlayingThis) Color.White else DividerDark
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .semantics(mergeDescendants = true) {
                                                role = Role.Button
                                                contentDescription =
                                                    if (isPlayingThis) "Jeda musik profil"
                                                    else "Putar musik profil"
                                            }
                                            .clickable {
                                                viewModel.onToggleMusic(
                                                    profileMusic, onShowMessage
                                                )
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(18.dp)
                                                .clip(CircleShape)
                                                .background(Color.White),
                                            contentAlignment = Alignment.Center
                                        ) {
                                        when {
                                            isLoadingThis -> CircularProgressIndicator(
                                                color = Color.Black,
                                                strokeWidth = 1.5.dp,
                                                modifier = Modifier.size(10.dp)
                                            )
                                            isPlayingThis -> Box(
                                                modifier = Modifier
                                                    .size(6.dp)
                                                    .background(Color.Black, RoundedCornerShape(1.5.dp))
                                            )
                                            else -> Icon(
                                                imageVector = Icons.Default.PlayArrow,
                                                contentDescription = null,
                                                tint = Color.Black,
                                                modifier = Modifier.size(12.dp)
                                            )
                                        }
                                        }
                                    }
                                    Text(
                                        modifier = Modifier
                                            .widthIn(max = 95.dp)
                                            .heightIn(min = 48.dp)
                                            .wrapContentHeight(
                                                Alignment.CenterVertically
                                            )
                                            .semantics(mergeDescendants = true) {
                                                role = Role.Button
                                                contentDescription =
                                                    "Ganti musik profil"
                                            }
                                            .clickable {
                                                viewModel.onMusicPickerShown()
                                            },
                                        text = "${profileMusic.title} · ${profileMusic.artist}",
                                        color = TextPrimary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            if (isPlayingThis) {
                                if (activeLyric.isNotBlank()) {
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Box(
                                        modifier = Modifier
                                            .widthIn(max = 150.dp)
                                            .height(30.dp)
                                            .clipToBounds(),
                                        contentAlignment = Alignment.CenterStart
                                    ) {
                                        AnimatedContent(
                                            targetState = activeLyric,
                                            transitionSpec = {
                                                (slideInVertically(tween(380)) { it } + fadeIn(tween(320)))
                                                    .togetherWith(
                                                        slideOutVertically(tween(380)) { -it } + fadeOut(tween(260))
                                                    )
                                            },
                                            label = "profileLyricScroll"
                                        ) { line ->
                                            Text(
                                                text = line,
                                                color = Color.White.copy(alpha = 0.88f),
                                                fontSize = 11.sp,
                                                lineHeight = 14.sp,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.width(8.dp))
                                MiniAudioSpectrum(
                                    bpm = trackBpm,
                                    isAudioOutputting = ProfileMusicPlayer.isAudioOutputting,
                                    positionSec = ProfileMusicPlayer.currentPositionSeconds,
                                    lyrics = lyrics,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 4.dp)
                                )
                            }
                        }
                    } else {
                        Surface(
                            modifier = Modifier.minimumInteractiveComponentSize().semantics(mergeDescendants = true) { role = Role.Button }.clickable { viewModel.onMusicPickerShown() },
                            shape = RoundedCornerShape(50),
                            color = CardDark,
                            border = androidx.compose.foundation.BorderStroke(1.dp, DividerDark)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = "Tambah musik",
                                    tint = MintSecondary,
                                    modifier = Modifier.size(12.dp)
                                )
                                Text(
                                    text = "Musik Profil",
                                    color = TextPrimary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Button(
                        onClick = onNavigateToAccountInfo,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CardDarkSecondary,
                            contentColor = TextPrimary
                        ),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = "Edit Profil",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(22.dp))
        }

        // Cloud sync failures must reach the user: profile, shelves,
        // or progress that never reached the cloud used to fail
        // silently. Retry resends failed writes and re-pulls;
        // dismiss clears the standing error.
        data.syncError?.let { syncError ->
            item {
                Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                    Surface(
                        color = CardDark,
                        shape = RoundedCornerShape(12.dp),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp, Color(0xFFFF8A80)
                        )
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = "Sinkronisasi cloud gagal",
                                color = Color(0xFFFF8A80),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = syncError,
                                color = TextSecondary,
                                fontSize = 12.sp
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = { viewModel.onRetrySync() },
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text("Coba sinkron lagi", fontSize = 12.sp)
                                }
                                OutlinedButton(
                                    onClick = { viewModel.onDismissSyncError() },
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text("Tutup", fontSize = 12.sp)
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(22.dp))
                }
            }
        }

        item {
            val birthDate = uiState.birthDate
            val showDatePicker = uiState.showDatePicker
            val confirmedAdult = uiState.confirmedAdult
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                SectionHeader(title = "Verifikasi Umur 18+")
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = when {
                        birthDate == null ->
                            "Sumber 18+ disembunyikan sampai tanggal lahirmu terverifikasi."
                        viewModel.isAdultVerified() ->
                            "Terverifikasi 18+. Sumber dewasa tampil di katalog."
                        else ->
                            "Umur di bawah 18. Sumber dewasa tetap disembunyikan."
                    },
                    color = TextMuted,
                    fontSize = 12.sp
                )
                if (birthDate == null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .toggleable(
                                value = confirmedAdult,
                                role = Role.Checkbox,
                                onValueChange = { viewModel.onConfirmedAdultChange(it) }
                            )
                    ) {
                        // Decorative: the row is the one
                        // toggleable control carrying the label.
                        // A null callback makes Material3 use
                        // disabled colors, so map those back to
                        // the active palette.
                        Checkbox(
                            checked = confirmedAdult,
                            onCheckedChange = null,
                            modifier = Modifier.clearAndSetSemantics {},
                            colors = CheckboxDefaults.colors(
                                checkedColor = MintPrimary,
                                checkmarkColor = BgDark,
                                uncheckedColor = TextMuted,
                                disabledCheckedColor = MintPrimary,
                                disabledUncheckedColor = TextMuted,
                                disabledCheckmarkColor = BgDark
                            )
                        )
                        Text(
                            text = "Saya menyatakan sudah berusia 18 tahun atau lebih",
                            color = Color.White,
                            fontSize = 12.sp
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .semantics(mergeDescendants = true) { role = Role.Button }
                            .clickable(enabled = confirmedAdult) { viewModel.onDatePickerShown() },
                        color = if (confirmedAdult) CardDark else CardDark.copy(alpha = 0.4f),
                        shape = RoundedCornerShape(8.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
                    ) {
                        Text(
                            text = "Isi tanggal lahir",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                    Text(
                        text = "Tanggal lahir terkunci setelah disimpan.",
                        color = TextMuted,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
            }
            @OptIn(ExperimentalMaterial3Api::class)
            if (showDatePicker) {
                val pickerState = rememberDatePickerState()
                DatePickerDialog(
                    onDismissRequest = { viewModel.onDatePickerDismissed() },
                    confirmButton = {
                        TextButton(onClick = {
                            viewModel.onBirthDateSelected(pickerState.selectedDateMillis)
                        }) { Text("Simpan") }
                    },
                    dismissButton = {
                        TextButton(onClick = { viewModel.onDatePickerDismissed() }) { Text("Batal") }
                    }
                ) {
                    DatePicker(state = pickerState)
                }
            }
            Spacer(modifier = Modifier.height(22.dp))
        }

        item {
            DownloadFolderSection()
            Spacer(modifier = Modifier.height(22.dp))
        }

        item {
            CrashReportSection(onShowMessage = onShowMessage)
        }

        item {
            val accurateGenres = data.accurateGenres
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                SectionHeader(title = "Genre Favorit")
                Spacer(modifier = Modifier.height(10.dp))
                if (accurateGenres.isEmpty()) {
                    Text(
                        text = "Belum ada genre favorit. Mulai baca novel atau komik untuk mengisi otomatis.",
                        color = TextMuted,
                        fontSize = 12.sp
                    )
                } else {
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        accurateGenres.forEach { genre ->
                            Surface(
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .semantics(mergeDescendants = true) {
                                        role = Role.Button
                                    }
                                    .clickable { onGenreClick(genre) },
                                color = CardDark,
                                shape = RoundedCornerShape(8.dp),
                                border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
                            ) {
                                Text(
                                    text = genre,
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(22.dp))
        }

        item {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                SectionHeader(
                    title = "Koleksi (${orderedCollectionKeys.size})",
                    trailingText = if (orderedCollectionKeys.isEmpty()) null else if (isManagingCollection) "Selesai" else "Kelola ›",
                    onTrailingClick = { viewModel.onToggleManaging() }
                )
                if (isManagingCollection && orderedCollectionKeys.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    ManageCollectionToolbar(
                        allSelected = allCollectionSelected,
                        selectedCount = selectedCollectionKeys.size,
                        onToggleSelectAll = {
                            viewModel.onToggleSelectAll(orderedCollectionKeys)
                        },
                        onDeleteSelected = { viewModel.onDeleteSelected() }
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))

                if (orderedCollectionKeys.isEmpty()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = CardDark,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            text = "Belum ada novel atau komik di koleksimu. Buka novel atau komik lalu ketuk Simpan untuk menambah koleksi!",
                            color = TextMuted,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                } else {
                    ManageableCollectionGrid(
                        itemMap = collectionItemMap,
                        orderKeys = collectionOrderKeys,
                        orderedKeys = orderedCollectionKeys,
                        isManaging = isManagingCollection,
                        selectedKeys = selectedCollectionKeys,
                        onToggleSelect = { itemKey -> viewModel.onToggleSelect(itemKey) },
                        onItemClick = { itemObj ->
                            when (val payload = itemObj.payload) {
                                is ComicItem -> onComicClick(payload.id)
                                is Novel -> onNovelClick(payload.id)
                            }
                        },
                        onDraggingChange = { viewModel.onDraggingChange(it) },
                        onPersistOrder = { viewModel.onPersistOrder(it) }
                    )
                }
            }
            Spacer(modifier = Modifier.height(28.dp))
        }
    }

    if (showMusicPicker) {
        ProfileMusicPickerSheet(
            onDismiss = { viewModel.onMusicPickerDismissed() },
            onSelectTrack = { selected -> viewModel.onMusicTrackSelected(selected) },
            onShowMessage = onShowMessage
        )
    }

    trimmingTrack?.let { track ->
        ProfileMusicTrimmerSheet(
            track = track,
            onDismiss = { viewModel.onTrimmerDismissed() },
            onConfirm = { trimmed ->
                viewModel.onTrimmerConfirmed(trimmed)
                onShowMessage("Musik profil dipasang!")
            },
            onShowMessage = onShowMessage
        )
    }
}


/**
 * Local crash reports, shared by the signed-in profile and the guest
 * prompt: crashes happen signed out too. Shown only when a report
 * exists. Nothing is sent anywhere from here unless the user taps
 * copy or share; reports live in private storage until deleted.
 */
@Composable
private fun CrashReportSection(onShowMessage: (String) -> Unit = {}) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    var refreshKey by remember { mutableIntStateOf(0) }
    val reports = remember(refreshKey) { CrashReporter.listReports(context) }
    var openReport by remember { mutableStateOf<File?>(null) }
    if (reports.isEmpty()) return

    Column(modifier = Modifier.padding(horizontal = 16.dp)) {
        SectionHeader(title = "Laporan Crash (${reports.size})")
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = "Aplikasi sempat berhenti tiba-tiba. Laporan tersimpan hanya di perangkat ini " +
                "dan tidak terkirim ke mana pun. Bagikan ke pengembang bila ingin membantu perbaikan.",
            color = TextMuted,
            fontSize = 12.sp
        )
        Spacer(modifier = Modifier.height(10.dp))
        val dateFormat = remember { SimpleDateFormat("dd MMM yyyy HH:mm", Locale.forLanguageTag("id-ID")) }
        reports.forEach { report ->
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { openReport = report },
                color = CardDark,
                shape = RoundedCornerShape(8.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = dateFormat.format(Date(report.lastModified())),
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "${(report.length() + 1023) / 1024} KB ›",
                        color = TextMuted,
                        fontSize = 12.sp
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
        Surface(
            modifier = Modifier.clickable {
                val deleted = CrashReporter.deleteAllReports(context)
                refreshKey++
                onShowMessage(
                    if (deleted) "Semua laporan crash dihapus"
                    else "Sebagian laporan gagal dihapus"
                )
            },
            color = CardDark,
            shape = RoundedCornerShape(8.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
        ) {
            Text(
                text = "Hapus semua laporan",
                color = Color(0xFFFF8A80),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            )
        }
        Spacer(modifier = Modifier.height(22.dp))
    }

    openReport?.let { report ->
        val reportText = remember(report) { CrashReporter.readReport(report) }
        AlertDialog(
            onDismissRequest = { openReport = null },
            title = { Text("Laporan Crash", fontSize = 15.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text(
                        text = reportText,
                        color = TextSecondary,
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier
                            .heightIn(max = 320.dp)
                            .verticalScroll(androidx.compose.foundation.rememberScrollState())
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                clipboardManager.setText(AnnotatedString(reportText))
                                onShowMessage("Laporan crash disalin")
                            },
                            shape = RoundedCornerShape(8.dp)
                        ) { Text("Salin", fontSize = 12.sp) }
                        OutlinedButton(
                            onClick = {
                                val send = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, "Literate crash report")
                                    putExtra(Intent.EXTRA_TEXT, reportText)
                                }
                                runCatching {
                                    context.startActivity(
                                        Intent.createChooser(send, "Bagikan laporan crash")
                                    )
                                }
                            },
                            shape = RoundedCornerShape(8.dp)
                        ) { Text("Bagikan", fontSize = 12.sp) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { openReport = null }) { Text("Tutup") }
            },
            dismissButton = {
                TextButton(onClick = {
                    val deleted = CrashReporter.deleteReport(report)
                    openReport = null
                    refreshKey++
                    onShowMessage(
                        if (deleted) "Laporan crash dihapus"
                        else "Laporan gagal dihapus"
                    )
                }) { Text("Hapus", color = Color(0xFFFF8A80)) }
            }
        )
    }
}

/**
 * Download-folder settings, shared by the signed-in profile and the
 * guest prompt: guests can download too, so the folder choice, export
 * errors, and the retry action must not hide behind sign-in.
 */
@Composable
private fun DownloadFolderSection() {
    var exportFolder by remember { mutableStateOf(DownloadManager.exportTreeUri()?.toString()) }
    val folderPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null && DownloadManager.setExportTree(uri)) {
            exportFolder = uri.toString()
        }
    }
    Column(modifier = Modifier.padding(horizontal = 16.dp)) {
        SectionHeader(title = "Folder Download")
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = if (exportFolder == null) {
                "Belum dipilih. Download hanya tersimpan di dalam aplikasi."
            } else {
                "Download juga disalin ke folder pilihanmu dan bisa dibuka dari file manager."
            },
            color = TextMuted,
            fontSize = 12.sp
        )
        DownloadManager.downloadError?.let { error ->
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = error,
                color = Color(0xFFFF8A80),
                fontSize = 12.sp
            )
        }
        DownloadManager.exportError?.let { error ->
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = error,
                color = Color(0xFFFF8A80),
                fontSize = 12.sp
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        Surface(
            modifier = Modifier.clickable { folderPicker.launch(null) },
            color = CardDark,
            shape = RoundedCornerShape(8.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
        ) {
            Text(
                text = if (exportFolder == null) "Pilih folder download" else "Ganti folder download",
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            )
        }
        if (exportFolder != null) {
            Spacer(modifier = Modifier.height(8.dp))
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            Surface(
                modifier = Modifier.clickable(enabled = !DownloadManager.isRetryingExport) {
                    scope.launch { DownloadManager.retryExports() }
                },
                color = CardDark,
                shape = RoundedCornerShape(8.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
            ) {
                Text(
                    text = if (DownloadManager.isRetryingExport) {
                        "Menyalin ulang..."
                    } else {
                        "Salin ulang semua download ke folder ini"
                    },
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun GuestProfilePrompt(
    isSyncingAuthProfile: Boolean = false,
    onSignInClick: () -> Unit,
    onSignUpClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        if (isSyncingAuthProfile) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CircularProgressIndicator(
                    color = MintPrimary,
                    strokeWidth = 3.dp,
                    modifier = Modifier.size(36.dp)
                )
                Text(
                    text = "Memuat profil...",
                    color = TextSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        } else {
            Column(
                modifier = Modifier.widthIn(max = 280.dp).verticalScroll(androidx.compose.foundation.rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Masuk ke Akun Literate",
                    color = TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = "Masuk atau daftar untuk melihat dan mengatur profilmu.",
                    color = TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(6.dp))
                Button(
                    onClick = onSignInClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color.Black
                    )
                ) {
                    Text("Sign In", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onSignUpClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, ButtonDarkBorder),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = TextPrimary
                    )
                ) {
                    Text("Sign Up", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(modifier = Modifier.height(20.dp))
                DownloadFolderSection()
                CrashReportSection()
            }
        }
    }
}

@Composable
private fun MiniAudioSpectrum(
    bpm: Float,
    isAudioOutputting: Boolean,
    positionSec: Float,
    lyrics: List<LyricLine>,
    modifier: Modifier = Modifier
) {

    val sectionEnergy = remember(isAudioOutputting, positionSec, lyrics) {
        if (!isAudioOutputting) {
            0f
        } else if (lyrics.isEmpty()) {
            0.85f
        } else {
            val firstTime = lyrics.first().timeSec
            if (positionSec < firstTime - 1.5f) {

                0.14f
            } else {
                val curIdx = lyrics.indexOfLast { it.timeSec <= positionSec + 0.25f }
                if (curIdx < 0) {
                    0.2f
                } else {
                    val cur = lyrics[curIdx]
                    val next = lyrics.getOrNull(curIdx + 1)
                    val sinceLine = (positionSec - cur.timeSec).coerceAtLeast(0f)
                    val gapToNext = if (next != null) (next.timeSec - cur.timeSec) else 4f
                    when {

                        gapToNext > 5.5f && sinceLine > 3.2f -> 0.10f

                        sinceLine <= 2.6f -> 0.95f
                        else -> 0.45f
                    }
                }
            }
        }
    }
    val smoothEnergy by animateFloatAsState(
        targetValue = sectionEnergy,
        animationSpec = tween(durationMillis = 360),
        label = "spectrumSectionEnergy"
    )

    var timeSec by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        var startNanos = 0L
        while (true) {
            withFrameNanos { frameNanos ->
                if (startNanos == 0L) startNanos = frameNanos
                timeSec = (frameNanos - startNanos) / 1_000_000_000f
            }
        }
    }

    Canvas(
        modifier = modifier.height(20.dp)
    ) {
        val w = size.width
        val midY = size.height / 2f
        if (w <= 0f) return@Canvas

        val path = Path()
        val steps = 140

        val norm = ((bpm - 60f) / 100f).coerceIn(0f, 1.25f)
        val tempoHz = 0.55f + norm * 0.7f + norm * norm * 2.5f
        val beatPulse = kotlin.math.abs(kotlin.math.sin((timeSec * tempoHz * kotlin.math.PI).toDouble())).toFloat()
        val phraseSwell = kotlin.math.abs(kotlin.math.sin((timeSec * tempoHz * kotlin.math.PI * 0.45f + 0.8f).toDouble())).toFloat()
        val dynamicLevel = ((0.20f + 0.80f * (0.65f * beatPulse + 0.35f * phraseSwell)) * smoothEnergy)
            .coerceIn(0f, 1f)

        for (i in 0..steps) {
            val t = i.toFloat() / steps.toFloat()
            val x = t * w
            val bell = kotlin.math.sin(t * kotlin.math.PI).toFloat()
            val spatialEnv = 0.40f + 0.60f * kotlin.math.abs(
                kotlin.math.sin((t * 5.5f + timeSec * tempoHz * 0.8f).toDouble())
            ).toFloat()
            val carrier = kotlin.math.sin((t * 42f - timeSec * tempoHz * 3.0f).toDouble()).toFloat()
            val y = midY + carrier * bell * spatialEnv * dynamicLevel * (size.height * 0.45f)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(
            path = path,
            color = Color.White.copy(alpha = 0.92f),
            style = Stroke(
                width = 1.4.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )
    }
}

@Composable
private fun StatColumn(
    number: String,
    label: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = number,
            color = TextPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            color = TextSecondary,
            fontSize = 11.sp
        )
    }
}
