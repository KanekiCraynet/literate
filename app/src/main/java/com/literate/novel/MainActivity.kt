package com.literate.novel

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.literate.novel.data.AppUpdater
import com.literate.novel.data.ComicItem
import com.literate.novel.data.ComicRepository
import com.literate.novel.data.DownloadManager
import com.literate.novel.data.GuestStorage
import com.literate.novel.data.LiterateCache
import com.literate.novel.data.Novel
import com.literate.novel.data.NovelRepository
import com.literate.novel.data.SupabaseSync
import com.literate.novel.ui.components.AppUpdateCard
import com.literate.novel.ui.components.LiterateBottomBar
import com.literate.novel.ui.components.LiterateIcons
import com.literate.novel.ui.components.LiterateTopBar
import com.literate.novel.ui.components.NavigationTab
import com.literate.novel.ui.dialogs.AuthDialog
import com.literate.novel.ui.dialogs.BookmarkDialog
import com.literate.novel.ui.dialogs.PostLoginUsernameDialog
import com.literate.novel.ui.dialogs.RatingDialog
import com.literate.novel.ui.screens.*
import com.literate.novel.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AppSubScreen {
    NONE,
    GLOBAL_SEARCH,
    INFORMASI_AKUN,
    EDIT_PROFIL,
    NOTIFIKASI,
    PRIVASI,
    BANTUAN
}

class MainActivity : ComponentActivity() {
    private var pendingOAuthUri by mutableStateOf<android.net.Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Edge-to-edge (enforced at targetSdk 35+): draw behind the
        // system bars with transparent bars; every screen pads with
        // safeDrawing insets (top/bottom bars, drawer, readers) and
        // the Scaffold content uses WindowInsets.safeDrawing + IME.
        // Dark style = light icons, matching the always-dark theme.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )

        // Synchronous startup, kept minimal: the inits below only
        // store the application context and queue their disk work
        // on background scopes, except GuestStorage/NovelRepository,
        // whose preference snapshot the first frame renders from
        // (theme, profile, shelves). See docs/architecture.md,
        // "Startup".
        LiterateCache.init(applicationContext)
        DownloadManager.init(applicationContext)
        com.literate.novel.data.AgeGate.init(applicationContext)
        GuestStorage.init(applicationContext)
        NovelRepository.initGuestData()
        applyAppTheme(NovelRepository.appSettings.appTheme)
        handleOAuthIntent(intent)
        // Notification alarm re-arming (channel creation, prefs,
        // AlarmManager IPC) and the realtime sync loop do not
        // affect the first frame; run them after it is posted
        // instead of on the onCreate critical path.
        window.decorView.post {
            com.literate.novel.notifications.LiterateNotificationScheduler
                .syncSchedule(
                    applicationContext,
                    NovelRepository.notificationSettings
                )
            SupabaseSync.startRealtimeCollectionSync()
        }
        setContent {
            // Runtime permission must go through the Activity Result API;
            // requestPermissions() in onCreate never showed the dialog.
            // POST_NOTIFICATIONS is the only launch-time request left:
            // avatar/banner/font picking and the download folder go
            // through SAF (OpenDocument/OpenDocumentTree), which grants
            // per-file/tree access without a media/storage permission.
            // RequestMultiplePermissions with a single entry, not
            // RequestPermission: dismissing the prompt returns an
            // empty map here, while the single contract reports
            // false — which would persist a dismissal as an opt-out
            // and cancel the reminder alarms.
            val notificationPermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) { results ->
                if (results[android.Manifest.permission.POST_NOTIFICATIONS] == false) {
                    // Persist the opt-out so settings, scheduler, and the
                    // next launch all agree the user declined.
                    val updated = NovelRepository.notificationSettings.copy(appNotification = false)
                    NovelRepository.updateNotificationSettings(updated)
                    com.literate.novel.notifications.LiterateNotificationScheduler
                        .syncSchedule(applicationContext, updated)
                }
            }
            LaunchedEffect(Unit) {
                if (android.os.Build.VERSION.SDK_INT >= 33 &&
                    NovelRepository.notificationSettings.appNotification &&
                    checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                ) {
                    notificationPermissionLauncher.launch(
                        arrayOf(android.Manifest.permission.POST_NOTIFICATIONS)
                    )
                }
            }
            LiterateTheme(themeName = NovelRepository.appSettings.appTheme) {
                LiterateApp(
                    pendingOAuthUri = pendingOAuthUri,
                    onConsumeOAuthUri = { pendingOAuthUri = null }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        SupabaseSync.setForegroundActive(true)
    }

    override fun onPause() {
        SupabaseSync.setForegroundActive(false)
        super.onPause()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOAuthIntent(intent)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        LiterateCache.trimMemory(level)
    }

    private fun handleOAuthIntent(intent: android.content.Intent?) {
        val data = intent?.data ?: return
        if (data.scheme == "literate" && data.host == "auth-callback") {
            pendingOAuthUri = data
        }
    }
}

/**
 * Saves an enum by name for rememberSaveable. An unknown name
 * (state saved by an older build whose enum entries changed)
 * restores to the first entry instead of crashing.
 */
internal fun <T : Enum<T>> enumSaver(entries: List<T>): Saver<T, String> = Saver(
    save = { it.name },
    restore = { name -> entries.firstOrNull { it.name == name } ?: entries.first() }
)

@Composable
fun LiterateApp(
    pendingOAuthUri: android.net.Uri? = null,
    onConsumeOAuthUri: () -> Unit = {}
) {
    // Navigation state is saveable so process death (the system
    // killing the app in the background) restores the tab, open
    // detail, and reader instead of dropping the user back at
    // Beranda. Reader targets are decomposed into saveable
    // primitives because Pair/Triple are not Bundle-saveable.
    var currentTab by rememberSaveable(stateSaver = enumSaver(NavigationTab.entries)) {
        mutableStateOf(NavigationTab.BERANDA)
    }
    var currentSubScreen by rememberSaveable(stateSaver = enumSaver(AppSubScreen.entries)) {
        mutableStateOf(AppSubScreen.NONE)
    }
    var detailNovelId by rememberSaveable { mutableStateOf<String?>(null) }
    var detailComicId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedJelajahGenre by rememberSaveable { mutableStateOf("Semua") }
    var readingNovelId by rememberSaveable { mutableStateOf<String?>(null) }
    var readingChapter by rememberSaveable { mutableIntStateOf(1) }
    var comicReadingId by rememberSaveable { mutableStateOf<String?>(null) }
    var comicReadingChapter by rememberSaveable { mutableIntStateOf(1) }
    var comicReadingIsPosition by rememberSaveable { mutableStateOf(false) }
    val readingTarget: Pair<String, Int>? =
        readingNovelId?.let { it to readingChapter }
    val comicReadingTarget: Triple<String, Int, Boolean>? =
        comicReadingId?.let { Triple(it, comicReadingChapter, comicReadingIsPosition) }
    fun openReader(novelId: String, chapter: Int) {
        readingNovelId = novelId
        readingChapter = chapter
    }
    fun openComicReader(comicId: String, chapter: Int, isPosition: Boolean) {
        comicReadingId = comicId
        comicReadingChapter = chapter
        comicReadingIsPosition = isPosition
    }

    val tabs = remember { NavigationTab.entries }
    val pagerState = rememberPagerState(initialPage = tabs.indexOf(currentTab).coerceAtLeast(0)) { tabs.size }

    val context = androidx.compose.ui.platform.LocalContext.current

    LaunchedEffect(Unit) {
        AppUpdater.checkForUpdate(context)
    }

    var ratingNovelTarget by remember { mutableStateOf<Novel?>(null) }
    var showAuthDialog by remember { mutableStateOf(false) }
    var isSignUpDialog by remember { mutableStateOf(false) }

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    var showSidebarLogoutDialog by remember { mutableStateOf(false) }
    var cacheSizeLabel by remember { mutableStateOf("0 B") }

    val activeReading = readingTarget
    if (activeReading != null) {
        ReaderScreen(
            novelId = activeReading.first,
            initialChapterNumber = activeReading.second,
            onBackClick = { readingNovelId = null }
        )
        return
    }

    val activeComicReading = comicReadingTarget
    if (activeComicReading != null) {
        ComicReaderScreen(
            comicId = activeComicReading.first,
            initialChapterNumber = activeComicReading.second,
            initialChapterIsPosition = activeComicReading.third,
            onBackClick = { comicReadingId = null }
        )
        return
    }

    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val showMessage: (String) -> Unit = { msg ->
        coroutineScope.launch {
            snackbarHostState.showSnackbar(msg)
        }
    }

    LaunchedEffect(pendingOAuthUri) {
        val uri = pendingOAuthUri ?: return@LaunchedEffect
        onConsumeOAuthUri()
        coroutineScope.launch {
            val res = SupabaseSync.completeOAuthFromUri(uri)
            res.onSuccess { needsUser ->
                if (!needsUser) showMessage("Berhasil masuk dengan Google!")
            }.onFailure { err ->
                showMessage(err.message ?: "Gagal masuk dengan Google.")
            }
        }
    }

    LaunchedEffect(drawerState.isOpen) {
        if (drawerState.isOpen) {
            AppUpdater.checkForUpdate(context)
            cacheSizeLabel = withContext(Dispatchers.IO) {
                LiterateCache.getFormattedCacheSize()
            }
        }
    }

    LaunchedEffect(pagerState.currentPage) {
        currentTab = tabs[pagerState.currentPage]
    }
    val selectTabSmooth: (NavigationTab) -> Unit = { tab ->
        detailNovelId = null
        detailComicId = null
        currentTab = tab
        currentSubScreen = AppSubScreen.NONE
        coroutineScope.launch {
            pagerState.scrollToPage(tab.ordinal)
        }
    }

    val navigateFromSidebar: (NavigationTab, AppSubScreen) -> Unit = { tab, sub ->
        if (tab == NavigationTab.CARI) selectedJelajahGenre = "Semua"
        detailNovelId = null
        detailComicId = null
        currentTab = tab
        currentSubScreen = sub
        coroutineScope.launch {
            drawerState.close()
            pagerState.scrollToPage(tab.ordinal)
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        scrimColor = Color(0xAA000000),
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = CardDark,
                drawerContentColor = TextPrimary,
                modifier = Modifier.width(290.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .safeDrawingPadding()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 16.dp)
                ) {

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Surface(
                            color = MintPrimary,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = "LITERATE",
                                color = Color.Black,
                                fontWeight = FontWeight.Black,
                                fontSize = 15.sp,
                                letterSpacing = 1.sp,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                        Text(
                            text = "v${BuildConfig.VERSION_NAME}",
                            color = TextMuted,
                            fontSize = 11.sp
                        )
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    Surface(
                        color = InputBg,
                        shape = RoundedCornerShape(12.dp),
                        border = androidx.compose.foundation.BorderStroke(0.dp, Color.Transparent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { navigateFromSidebar(NavigationTab.PROFIL, AppSubScreen.NONE) }
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val sidebarAvatarPath = NovelRepository.avatarImagePath
                            val sidebarAvatarBitmap = produceState<androidx.compose.ui.graphics.ImageBitmap?>(initialValue = null, sidebarAvatarPath) {
                                value = if (sidebarAvatarPath.isNotBlank()) {
                                    withContext(Dispatchers.IO) {
                                        com.literate.novel.ui.components.decodeLocalImageDownsampled(sidebarAvatarPath, 160)
                                    }
                                } else null
                            }.value
                            val isGuestMode = !NovelRepository.isLoggedIn
                            Surface(
                                modifier = Modifier.size(42.dp),
                                shape = CircleShape,
                                color = if (isGuestMode) Color(0xFF2B2D31) else Color(NovelRepository.avatarColor),
                                border = androidx.compose.foundation.BorderStroke(0.dp, Color.Transparent)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    if (isGuestMode) {
                                        Icon(
                                            imageVector = Icons.Default.Person,
                                            contentDescription = "Guest",
                                            tint = TextSecondary,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    } else if (sidebarAvatarBitmap != null) {
                                        androidx.compose.foundation.Image(
                                            bitmap = sidebarAvatarBitmap,
                                            contentDescription = "Foto Profil",
                                            modifier = Modifier.fillMaxSize(),
                                            contentScale = androidx.compose.ui.layout.ContentScale.Crop
                                        )
                                    } else {
                                        Text(
                                            text = NovelRepository.avatarText,
                                            color = if (NovelRepository.avatarText == "[ Foto ]") TextSecondary else Color.White,
                                            fontSize = if (NovelRepository.avatarText == "[ Foto ]") 9.sp else 13.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = if (isGuestMode) "Guest" else NovelRepository.userProfile.name,
                                        color = TextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                if (!isGuestMode) {
                                    Text(
                                        text = "UID: ${NovelRepository.userProfile.uid}",
                                        color = TextMuted,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(18.dp))

                    Text(
                        text = "PENGATURAN AKUN",
                        color = TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )

                    SidebarNavItem(
                        label = "Pengaturan",
                        icon = Icons.Default.Settings,
                        isSelected = currentSubScreen == AppSubScreen.INFORMASI_AKUN,
                        onClick = { navigateFromSidebar(currentTab, AppSubScreen.INFORMASI_AKUN) }
                    )
                    SidebarNavItem(
                        label = "Notifikasi",
                        icon = Icons.Default.Notifications,
                        isSelected = currentSubScreen == AppSubScreen.NOTIFIKASI,
                        onClick = { navigateFromSidebar(currentTab, AppSubScreen.NOTIFIKASI) }
                    )
                    SidebarNavItem(
                        label = "Privasi",
                        icon = Icons.Default.Lock,
                        isSelected = currentSubScreen == AppSubScreen.PRIVASI,
                        onClick = { navigateFromSidebar(currentTab, AppSubScreen.PRIVASI) }
                    )
                    SidebarNavItem(
                        label = "Bantuan & Tentang",
                        icon = Icons.Default.Info,
                        isSelected = currentSubScreen == AppSubScreen.BANTUAN,
                        onClick = { navigateFromSidebar(currentTab, AppSubScreen.BANTUAN) }
                    )
                    if (NovelRepository.isLoggedIn) {
                        SidebarNavItem(
                            label = "Keluar Akun",
                            icon = Icons.AutoMirrored.Filled.ExitToApp,
                            isSelected = false,
                            onClick = { showSidebarLogoutDialog = true }
                        )
                    }

                    Spacer(modifier = Modifier.height(18.dp))
                    HorizontalDivider(color = DividerDark, thickness = 1.dp)
                    Spacer(modifier = Modifier.height(14.dp))

                    if (AppUpdater.availableUpdate != null) {
                        AppUpdateCard()
                        Spacer(modifier = Modifier.height(10.dp))
                    }

                    Surface(
                        color = InputBg,
                        shape = RoundedCornerShape(10.dp),
                        border = androidx.compose.foundation.BorderStroke(0.dp, Color.Transparent),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Cache Offline",
                                    color = TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = cacheSizeLabel,
                                    color = CyanAccent,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Cover & katalog tersimpan otomatis di memori HP agar loading instan.",
                                color = TextMuted,
                                fontSize = 10.sp,
                                lineHeight = 14.sp
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        coroutineScope.launch {
                                            withContext(Dispatchers.IO) {
                                                LiterateCache.clearAll()
                                            }
                                            cacheSizeLabel = "0 B"
                                            drawerState.close()
                                            showMessage("Cache berhasil dibersihkan!")
                                        }
                                    },
                                color = ButtonDarkBg,
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "Bersihkan Cache",
                                        color = TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    ) {
        Scaffold(
            topBar = {
                if (currentSubScreen != AppSubScreen.EDIT_PROFIL) {
                    LiterateTopBar(
                        isLoggedIn = NovelRepository.isLoggedIn,
                        userAvatarText = NovelRepository.avatarText,
                        userName = NovelRepository.userProfile.name,
                        userAvatarImagePath = NovelRepository.avatarImagePath,
                        userAvatarColor = NovelRepository.avatarColor,
                        onMenuClick = {
                            coroutineScope.launch { drawerState.open() }
                        },
                        onSearchClick = {
                            detailNovelId = null
                            detailComicId = null
                            currentSubScreen = AppSubScreen.GLOBAL_SEARCH
                        },
                        onProfileClick = {
                            detailNovelId = null
                            detailComicId = null
                            currentSubScreen = AppSubScreen.EDIT_PROFIL
                        },
                        onSignInClick = {
                            isSignUpDialog = false
                            showAuthDialog = true
                        },
                        onSignUpClick = {
                            isSignUpDialog = true
                            showAuthDialog = true
                        }
                    )
                }
            },
            bottomBar = {
                val showBottomBar = currentSubScreen != AppSubScreen.INFORMASI_AKUN &&
                    currentSubScreen != AppSubScreen.EDIT_PROFIL &&
                    currentSubScreen != AppSubScreen.NOTIFIKASI &&
                    currentSubScreen != AppSubScreen.PRIVASI &&
                    currentSubScreen != AppSubScreen.BANTUAN &&
                    currentSubScreen != AppSubScreen.GLOBAL_SEARCH
                if (showBottomBar) {
                    LiterateBottomBar(
                        currentTab = currentTab,
                        pagerPosition = pagerState.currentPage + pagerState.currentPageOffsetFraction,
                        isSwiping = pagerState.isScrollInProgress,
                        onTabSelected = selectTabSmooth
                    )
                }
            },
            snackbarHost = { SnackbarHost(snackbarHostState) },
            // Explicit: content insets cover system bars + cutout on
            // the sides the top/bottom bars do not already pad, and
            // the full top/bottom when a bar is hidden (sub-screens).
            contentWindowInsets = WindowInsets.safeDrawing,
            containerColor = BgDark
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    // Consume what innerPadding already covers so
                    // imePadding below only adds the part of the
                    // keyboard height beyond it, not the full IME
                    // inset on top of the bottom-bar/nav padding.
                    .consumeWindowInsets(innerPadding)
                    // Edge-to-edge windows no longer resize for the
                    // keyboard; pad content above the IME instead
                    // (search field/list stay visible while typing).
                    .imePadding()
                    .background(BgDark)
            ) {
                com.literate.novel.data.ProfileMusicPlayerHost()
                // No WebView preload: the profile music WebView is created
                // lazily only when a track needs it (see ProfileMusicPlayer).
                LaunchedEffect(NovelRepository.isLoggedIn) {
                    if (!NovelRepository.isLoggedIn) {
                        com.literate.novel.data.ProfileMusicPlayer.stop()
                    }
                }

                HorizontalPager(
                    state = pagerState,
                    beyondViewportPageCount = 1,
                    modifier = Modifier.fillMaxSize()
                ) { page ->
                    when (tabs[page]) {
                        NavigationTab.BERANDA -> {
                            BerandaScreen(
                                onNovelClick = { id -> detailNovelId = id },
                                onReadChapter = { id, chapterNum ->
                                    detailNovelId = id
                                    openReader(id, chapterNum)
                                },
                                onGenreClick = { genre ->
                                    selectedJelajahGenre = genre
                                    selectTabSmooth(NavigationTab.CARI)
                                },
                                onExploreAllClick = {
                                    selectedJelajahGenre = "Semua"
                                    selectTabSmooth(NavigationTab.CARI)
                                }
                            )
                        }
                        NavigationTab.CARI -> {
                            JelajahScreen(
                                initialGenre = selectedJelajahGenre,
                                onNovelClick = { id -> detailNovelId = id }
                            )
                        }
                        NavigationTab.KOMIK -> {
                            KomikScreen(
                                onComicClick = { cid -> detailComicId = cid }
                            )
                        }
                        NavigationTab.PERPUSTAKAAN -> {
                            PerpustakaanScreen(
                                isActiveTab = tabs[pagerState.currentPage] == NavigationTab.PERPUSTAKAAN,
                                onNovelClick = { id -> detailNovelId = id },
                                onReadChapter = { id, chapterNum ->
                                    openReader(id, chapterNum)
                                },
                                onReviewClick = { novel -> ratingNovelTarget = novel },
                                onBookmarkClick = { novel ->
                                    when (novel.bookshelf) {
                                        com.literate.novel.data.BookshelfType.READ -> {
                                            showMessage("Bacaan tetap ditandai selesai & tersimpan")
                                        }
                                        com.literate.novel.data.BookshelfType.WANT_TO_READ -> {
                                            NovelRepository.updateBookshelf(novel.id, null, novel.chaptersList)
                                            showMessage("Dihapus dari daftar simpan")
                                        }
                                        else -> {
                                            NovelRepository.updateBookshelf(novel.id, com.literate.novel.data.BookshelfType.WANT_TO_READ)
                                            showMessage("Disimpan ke daftar simpan")
                                        }
                                    }
                                },
                                onManageSavedClick = { showMessage("Daftar bacaan tersimpan") },
                                onComicClick = { cid -> detailComicId = cid },
                                onReadComicChapter = { cid, chNum, isPosition ->
                                    openComicReader(cid, chNum, isPosition)
                                }
                            )
                        }
                        NavigationTab.PROFIL -> {
                            ProfilScreen(
                                isActiveTab = tabs[pagerState.currentPage] == NavigationTab.PROFIL,
                                onNavigateToAccountInfo = { currentSubScreen = AppSubScreen.EDIT_PROFIL },
                                onNavigateToNotification = { currentSubScreen = AppSubScreen.NOTIFIKASI },
                                onNavigateToPrivacy = { currentSubScreen = AppSubScreen.PRIVASI },
                                onNavigateToHelp = { currentSubScreen = AppSubScreen.BANTUAN },
                                onNovelClick = { id -> detailNovelId = id },
                                onComicClick = { cid -> detailComicId = cid },
                                onGenreClick = { genre ->
                                    selectedJelajahGenre = genre
                                    selectTabSmooth(NavigationTab.CARI)
                                },
                                onEditReviewClick = {
                                    val targetId = detailNovelId ?: "lotm"
                                    ratingNovelTarget = NovelRepository.getNovelById(targetId)
                                },
                                onSignInClick = {
                                    isSignUpDialog = false
                                    showAuthDialog = true
                                },
                                onSignUpClick = {
                                    isSignUpDialog = true
                                    showAuthDialog = true
                                },
                                onShowMessage = showMessage
                            )
                        }
                    }
                }

                val activeOverlayKey = when {
                    detailNovelId != null -> "novel_${detailNovelId}"
                    detailComicId != null -> "comic_${detailComicId}"
                    currentSubScreen != AppSubScreen.NONE && currentSubScreen != AppSubScreen.GLOBAL_SEARCH -> "sub_${currentSubScreen.name}"
                    else -> ""
                }

                var globalSearchQuery by remember { mutableStateOf("") }
                var globalSearchScope by remember { mutableStateOf("Semua") }

                val isViewingProfil = tabs[pagerState.currentPage] == NavigationTab.PROFIL &&
                    activeOverlayKey.isEmpty() &&
                    currentSubScreen == AppSubScreen.NONE
                LaunchedEffect(isViewingProfil) {
                    com.literate.novel.data.ProfileMusicPlayer.setProfileActive(isViewingProfil)
                }
                val kickedMsg = SupabaseSync.sessionKickedMessage
                LaunchedEffect(kickedMsg) {
                    if (!kickedMsg.isNullOrBlank()) {
                        showMessage(kickedMsg)
                        SupabaseSync.clearSessionKickedMessage()
                    }
                }
                val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner) {
                    val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                        if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE ||
                            event == androidx.lifecycle.Lifecycle.Event.ON_STOP
                        ) {
                            com.literate.novel.data.ProfileMusicPlayer.stop()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        lifecycleOwner.lifecycle.removeObserver(observer)
                    }
                }

                if (activeOverlayKey.isNotEmpty() || currentSubScreen == AppSubScreen.GLOBAL_SEARCH) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) {
                                        val ev = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                                        ev.changes.forEach { it.consume() }
                                    }
                                }
                            }
                    )
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = currentSubScreen == AppSubScreen.GLOBAL_SEARCH,
                    enter = slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { it } + fadeIn(tween(180)),
                    exit = slideOutHorizontally(tween(220, easing = FastOutSlowInEasing)) { it } + fadeOut(tween(160))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(BgDark)
                            .clickable(
                                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                                indication = null,
                                onClick = {}
                            )
                    ) {
                        GlobalSearchScreen(
                            query = globalSearchQuery,
                            onQueryChange = { globalSearchQuery = it },
                            scopeFilter = globalSearchScope,
                            onScopeFilterChange = { globalSearchScope = it },
                            onBackClick = {
                                globalSearchQuery = ""
                                globalSearchScope = "Semua"
                                currentSubScreen = AppSubScreen.NONE
                            },
                            onNovelClick = { id -> detailNovelId = id },
                            onComicClick = { cid -> detailComicId = cid }
                        )
                    }
                }

                AnimatedContent(
                    targetState = activeOverlayKey,
                    modifier = Modifier.fillMaxSize(),
                    transitionSpec = {
                        val pushEasing = tween<androidx.compose.ui.unit.IntOffset>(260, easing = FastOutSlowInEasing)
                        val fadeSpec = tween<Float>(200, easing = FastOutSlowInEasing)
                        val transform = if (targetState.isNotEmpty() && initialState.isEmpty()) {
                            (slideInHorizontally(pushEasing) { it } + fadeIn(fadeSpec))
                                .togetherWith(fadeOut(tween(180)))
                        } else if (targetState.isEmpty() && initialState.isNotEmpty()) {
                            fadeIn(tween(180))
                                .togetherWith(slideOutHorizontally(pushEasing) { it } + fadeOut(fadeSpec))
                        } else {
                            (slideInHorizontally(pushEasing) { it / 2 } + fadeIn(fadeSpec))
                                .togetherWith(slideOutHorizontally(pushEasing) { -it / 3 } + fadeOut(tween(160)))
                        }
                        transform.using(null)
                    },
                    label = "OverlayScreenTransition"
                ) { viewKey ->
                    when {
                        viewKey.isEmpty() -> Unit
                        viewKey == "sub_${AppSubScreen.INFORMASI_AKUN.name}" -> {
                            Box(modifier = Modifier.fillMaxSize().background(BgDark)) {
                                InformasiAkunScreen(
                                    onBackClick = { currentSubScreen = AppSubScreen.NONE },
                                    onShowMessage = showMessage
                                )
                            }
                        }
                        viewKey == "sub_${AppSubScreen.EDIT_PROFIL.name}" -> {
                            Box(modifier = Modifier.fillMaxSize().background(BgDark)) {
                                EditProfilScreen(
                                    onBackClick = { currentSubScreen = AppSubScreen.NONE },
                                    onShowMessage = showMessage
                                )
                            }
                        }
                        viewKey == "sub_${AppSubScreen.NOTIFIKASI.name}" -> {
                            Box(modifier = Modifier.fillMaxSize().background(BgDark)) {
                                NotifikasiScreen(
                                    onBackClick = { currentSubScreen = AppSubScreen.NONE },
                                    onShowMessage = showMessage
                                )
                            }
                        }
                        viewKey == "sub_${AppSubScreen.PRIVASI.name}" -> {
                            Box(modifier = Modifier.fillMaxSize().background(BgDark)) {
                                PrivasiScreen(
                                    onBackClick = { currentSubScreen = AppSubScreen.NONE },
                                    onShowMessage = showMessage
                                )
                            }
                        }
                        viewKey == "sub_${AppSubScreen.BANTUAN.name}" -> {
                            Box(modifier = Modifier.fillMaxSize().background(BgDark)) {
                                BantuanScreen(
                                    onBackClick = { currentSubScreen = AppSubScreen.NONE },
                                    onShowMessage = showMessage
                                )
                            }
                        }
                        viewKey.startsWith("novel_") -> {
                            // Id from the view key, not current state:
                            // during the AnimatedContent transition the
                            // outgoing composition must keep rendering
                            // its own novel, not the incoming one.
                            Box(modifier = Modifier.fillMaxSize().background(BgDark)) {
                                DetailNovelScreen(
                                    novelId = viewKey.removePrefix("novel_"),
                                    onBackClick = { detailNovelId = null },
                                    onNovelClick = { id -> detailNovelId = id },
                                    onReadChapter = { id, chapterNum ->
                                        if (currentSubScreen == AppSubScreen.GLOBAL_SEARCH) {
                                            currentSubScreen = AppSubScreen.NONE
                                            globalSearchQuery = ""
                                            globalSearchScope = "Semua"
                                        }
                                        openReader(id, chapterNum)
                                    },
                                    onRateNowClick = { novel -> ratingNovelTarget = novel },
                                    onBookmarkClick = { novel ->
                                    when (novel.bookshelf) {
                                        com.literate.novel.data.BookshelfType.READ -> {
                                            showMessage("Bacaan tetap ditandai selesai & tersimpan")
                                        }
                                        com.literate.novel.data.BookshelfType.WANT_TO_READ -> {
                                            NovelRepository.updateBookshelf(novel.id, null, novel.chaptersList)
                                            showMessage("Dihapus dari daftar simpan")
                                        }
                                        else -> {
                                            NovelRepository.updateBookshelf(novel.id, com.literate.novel.data.BookshelfType.WANT_TO_READ)
                                            showMessage("Disimpan ke daftar simpan")
                                        }
                                    }
                                },
                                    onShowMessage = showMessage
                                )
                            }
                        }
                        viewKey.startsWith("comic_") && detailComicId != null -> {
                            Box(modifier = Modifier.fillMaxSize().background(BgDark)) {
                                ComicDetailScreen(
                                    comicId = detailComicId!!,
                                    onBackClick = { detailComicId = null },
                                    onReadChapter = { cid, chNum ->
                                        if (currentSubScreen == AppSubScreen.GLOBAL_SEARCH) {
                                            currentSubScreen = AppSubScreen.NONE
                                            globalSearchQuery = ""
                                            globalSearchScope = "Semua"
                                        }
                                        openComicReader(cid, chNum, false)
                                    },
                                    onBookmarkClick = { comic ->
                                        when (ComicRepository.getComicBookshelf(comic.id)) {
                                            com.literate.novel.data.BookshelfType.READ -> {
                                                showMessage("Komik tetap ditandai selesai & tersimpan")
                                            }
                                            com.literate.novel.data.BookshelfType.WANT_TO_READ -> {
                                                ComicRepository.updateComicBookshelf(comic, null)
                                                showMessage("Komik dihapus dari daftar simpan")
                                            }
                                            else -> {
                                                ComicRepository.updateComicBookshelf(comic, com.literate.novel.data.BookshelfType.WANT_TO_READ)
                                                showMessage("Komik disimpan ke daftar simpan")
                                            }
                                        }
                                    },
                                    onShowMessage = showMessage
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    androidx.activity.compose.BackHandler(
        enabled = currentSubScreen != AppSubScreen.NONE && detailNovelId == null && detailComicId == null
    ) {
        currentSubScreen = AppSubScreen.NONE
    }
    androidx.activity.compose.BackHandler(enabled = drawerState.isOpen || drawerState.isAnimationRunning) {
        coroutineScope.launch { drawerState.close() }
    }

    if (showSidebarLogoutDialog) {
        AlertDialog(
            onDismissRequest = { showSidebarLogoutDialog = false },
            containerColor = CardDark,
            title = {
                Text("Keluar Akun?", color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            },
            text = {
                Text("Kamu bisa masuk kembali kapan saja menggunakan tombol Sign in di atas.", color = TextSecondary, fontSize = 13.sp)
            },
            confirmButton = {
                TextButton(onClick = {
                    NovelRepository.signOut()
                    showSidebarLogoutDialog = false
                    coroutineScope.launch { drawerState.close() }
                    showMessage("Berhasil keluar dari akun.")
                }) {
                    Text("Keluar", color = MintPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showSidebarLogoutDialog = false }) {
                    Text("Batal", color = TextSecondary)
                }
            }
        )
    }

    if (showAuthDialog) {
        AuthDialog(
            isSignUp = isSignUpDialog,
            onDismiss = { showAuthDialog = false },
            onSuccess = showMessage
        )
    }

    if (SupabaseSync.needsUsernameSetup) {
        PostLoginUsernameDialog(onSuccess = showMessage)
    }
}

@Composable
private fun SidebarNavItem(
    label: String,
    icon: ImageVector,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clickable(onClick = onClick),
        color = if (isSelected) InputBg else Color.Transparent,
        shape = RoundedCornerShape(10.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (isSelected) MintPrimary else TextSecondary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = label,
                color = if (isSelected) MintPrimary else TextPrimary,
                fontSize = 13.sp,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
            )
        }
    }
}
