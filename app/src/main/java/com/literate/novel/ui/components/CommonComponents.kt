package com.literate.novel.ui.components

import com.literate.novel.data.imageRefererFor
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.literate.novel.data.LiterateCache
import com.literate.novel.data.sanitizeUrlForLog
import com.literate.novel.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt
import com.literate.novel.core.AppLog

@Composable
fun SystemBarsFullscreenEffect(isFullscreen: Boolean) {
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(view, isFullscreen) {
        val window = (view.context as? android.app.Activity)?.window
        if (window != null) {
            val controller = WindowCompat.getInsetsController(window, view)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (isFullscreen) {
                controller.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            val w = (view.context as? android.app.Activity)?.window
            if (w != null) {
                WindowCompat.getInsetsController(w, view).show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }
}

/**
 * System-bar icon contrast for screens whose surface behind the
 * transparent edge-to-edge bars is light (reader Sepia/Light themes):
 * dark icons on light bars, restored to the app's light-on-dark
 * default when the screen leaves composition.
 */
@Composable
fun SystemBarIconContrastEffect(lightBars: Boolean) {
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(view, lightBars) {
        val window = (view.context as? android.app.Activity)?.window
        if (window != null) {
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = lightBars
            controller.isAppearanceLightNavigationBars = lightBars
        }
        onDispose {
            val w = (view.context as? android.app.Activity)?.window
            if (w != null) {
                val controller = WindowCompat.getInsetsController(w, view)
                controller.isAppearanceLightStatusBars = false
                controller.isAppearanceLightNavigationBars = false
            }
        }
    }
}




@Composable
fun NetworkImage(
    url: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    showPlaceholderText: Boolean = true,
    fallbackTitle: String? = contentDescription,
    highRes: Boolean = false
) {
    val cacheKey = remember(url, fallbackTitle, highRes) {
        val titleKey = fallbackTitle?.trim()?.lowercase().orEmpty()
        val base = when {
            url.isBlank() -> "title:$titleKey"
            // Title-scoped: a fallback cover resolved for one
            // title must not be served to another title that
            // shares the same dead provider URL (PR #145 review).
            !highRes && titleKey.isNotBlank() -> "$url|title:$titleKey"
            else -> url
        }
        if (highRes) "hd_$base" else base
    }
    var bitmap by remember(cacheKey) {
        // Provider images live in RAM under the shared
        // provider key, not the title-scoped key, so another
        // screen whose title variant differs reuses them.
        val providerRamKey = "img2_" + if (highRes) "hd_$url" else url
        mutableStateOf(
            ImageCache.getRam(cacheKey)
                ?: ImageCache.getRam(providerRamKey)
        )
    }
    var isLoading by remember(cacheKey) {
        mutableStateOf(bitmap == null && (url.isNotBlank() || !fallbackTitle.isNullOrBlank()))
    }

    LaunchedEffect(cacheKey) {
        if (bitmap == null) {
            isLoading = true
            try {
                val loaded = withContext(Dispatchers.IO) {
                try {
                    if (url.startsWith("asset://")) {
                        LiterateCache.getBitmapFromAssets(url.removePrefix("asset://"))?.let {
                            return@withContext it
                        }
                    }
                    if (url.startsWith("file://")) {
                        val filePath = url.removePrefix("file://")
                        val localFile = java.io.File(filePath)
                        if (!LiterateCache.isSafeLocalMediaFile(localFile)) return@withContext null
                        return@withContext decodeDownsampledFile(
                            filePath,
                            reqMaxPx = if (LiterateCache.isLowRamDeviceTier) 600 else 900,
                            highRes = highRes
                        )?.also {
                            ImageCache.putRamOnly(cacheKey, it)
                        }
                    }
                    ImageCache.getDisk(cacheKey)?.let { return@withContext it }

                    // Every provider image goes through ResilientHttp
                    // (system DNS, DoH fallback when the ISP blocks
                    // it). SafeHttps validation resolved via system
                    // DNS first, which is exactly what an ISP block
                    // breaks, so only nhentai covers loaded there.
                    // No host allowlist: CDNs vary per provider/cover.
                    // isPublicHttpsUrl + private-answer-dropping DNS
                    // + per-redirect revalidation are the SSRF guard.
                    suspend fun download(candidate: String, isFallback: Boolean = false): Bitmap? {
                        if (candidate.isBlank() ||
                            !com.literate.novel.core.network.ResilientHttp.isPublicHttpsUrl(candidate)
                        ) return null
                        val candidateKey = if (highRes) "hd_$candidate" else candidate
                        // Namespaced provider entry: successful
                        // provider images stay reusable across
                        // screens, and a legacy bare-URL entry
                        // (possibly another title's fallback) is
                        // never read for a title-scoped request.
                        val providerDiskKey = "img2_$candidateKey"
                        // cacheInRam=false: the bitmap enters RAM
                        // once, under cacheKey below, not twice
                        // under both keys (byteCount charged per
                        // entry would halve retained reader pages).
                        ImageCache.getDisk(providerDiskKey, cacheInRam = false)?.let {
                            // Fallback covers persist title-scoped;
                            // provider images stay under the shared
                            // provider key in RAM so any title key
                            // for this URL reuses the one entry.
                            if (isFallback) ImageCache.put(cacheKey, it)
                            else ImageCache.putRamOnly(providerDiskKey, it)
                            return it
                        }
                        if (ImageCache.isImageUrlDead(candidate)) return null
                        val result = ImageCache.imageDownloadSemaphore.withPermit {
                            com.literate.novel.core.network.ResilientHttp.getBytesPublicResult(
                                candidate, referer = imageRefererFor(candidate)
                            )
                        }
                        val bytes = result.bytes
                        if (bytes == null) {
                            if (ImageCache.isDeadImageFailure(result.failure)) {
                                ImageCache.markImageUrlDead(candidate)
                            }
                            android.util.Log.d(
                                "LITERATE_NET",
                                "IMG ERR ${result.failure} | ${sanitizeUrlForLog(candidate)}"
                            )
                            return null
                        }
                        return decodeDownsampledBitmap(
                            bytes,
                            reqMaxPx = if (LiterateCache.isLowRamDeviceTier) 600 else 900,
                            highRes = highRes
                        )?.also {
                            if (isFallback) {
                                // Title-resolved fallback covers
                                // persist only under the
                                // title-scoped key, never shared
                                // through the provider entry.
                                ImageCache.put(cacheKey, it)
                            } else {
                                // Provider image: one disk entry
                                // and one RAM entry, both under
                                // the shared provider key, reused
                                // across differing title keys.
                                ImageCache.putDiskOnly(providerDiskKey, it)
                                ImageCache.putRamOnly(providerDiskKey, it)
                            }
                        }
                    }

                    val providerUrl = if (url.isNotBlank() && !url.startsWith("asset://")) url else ""
                    download(providerUrl)?.let { return@withContext it }
                    // Dead provider cover (404/410, remembered in
                    // ImageCache): resolve a cover by title once
                    // instead of re-requesting the dead URL on
                    // every list visit. Reader pages (highRes)
                    // never take this path.
                    if (!highRes && !fallbackTitle.isNullOrBlank() &&
                        (providerUrl.isBlank() || ImageCache.isImageUrlDead(providerUrl))
                    ) {
                        val resolved = ImageCache.resolveCoverUrl(fallbackTitle)
                        if (resolved != providerUrl) {
                            download(resolved, isFallback = true)?.let { return@withContext it }
                        }
                    }
                    null
                } catch (e: Exception) {
                    AppLog.swallowed("CommonComponents", e)
                    null
                }
            }
                if (loaded != null) {
                    bitmap = loaded
                }
            } finally {
                isLoading = false
            }
        }
    }

    val currentBmp = bitmap
    if (currentBmp != null) {
        if (highRes && contentScale != ContentScale.Crop && currentBmp.height > 2048 && currentBmp.width > 0) {
            // Tall page: draw 2048px-high source rects of the one
            // decoded bitmap (GPU texture limit) instead of
            // Bitmap.createBitmap slice copies, which duplicated
            // the whole page in RAM on top of the cached original.
            val imageBitmap = remember(currentBmp) { currentBmp.asImageBitmap() }
            val sliceTops = remember(currentBmp) {
                val tops = ArrayList<Int>()
                var y = 0
                while (y < currentBmp.height) { tops.add(y); y += 2048 }
                tops
            }
            Column(
                modifier = modifier.semantics {
                    if (contentDescription != null) {
                        this.contentDescription = contentDescription
                    }
                }
            ) {
                sliceTops.forEach { top ->
                    val sliceH = (currentBmp.height - top).coerceAtMost(2048)
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(currentBmp.width.toFloat() / sliceH.toFloat())
                    ) {
                        drawImage(
                            image = imageBitmap,
                            srcOffset = IntOffset(0, top),
                            srcSize = IntSize(currentBmp.width, sliceH),
                            dstSize = IntSize(
                                size.width.roundToInt().coerceAtLeast(1),
                                size.height.roundToInt().coerceAtLeast(1)
                            )
                        )
                    }
                }
            }
        } else {
            val imgBitmap = remember(currentBmp) { currentBmp.asImageBitmap() }
            val imgModifier = if (highRes && contentScale != ContentScale.Crop && currentBmp.height > 0) {
                modifier.aspectRatio(currentBmp.width.toFloat() / currentBmp.height.toFloat())
            } else {
                modifier.clipToBounds()
            }
            Image(
                bitmap = imgBitmap,
                contentDescription = contentDescription,
                modifier = imgModifier,
                contentScale = if (highRes && contentScale != ContentScale.Crop) ContentScale.FillBounds else contentScale
            )
        }
    } else {
        val placeholderModifier = if (highRes && contentScale != ContentScale.Crop) modifier.height(320.dp) else modifier
        Box(
            modifier = placeholderModifier.background(CardDarkSecondary),
            contentAlignment = Alignment.Center
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(if (highRes) 26.dp else 18.dp),
                    color = MintPrimary,
                    strokeWidth = 2.dp
                )
            } else if (showPlaceholderText && !fallbackTitle.isNullOrBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.Bottom
                ) {
                    Text(
                        text = fallbackTitle,
                        color = TextPrimary.copy(alpha = 0.85f),
                        fontFamily = FontFamily.Serif,
                        fontSize = 11.sp,
                        lineHeight = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
fun LiterateTopBar(
    isLoggedIn: Boolean = false,
    userAvatarText: String = "G",
    userName: String = "Tamu",
    userAvatarImagePath: String = "",
    userAvatarColor: Long = 0xFF1F1E2E,
    onMenuClick: () -> Unit = {},
    onSearchClick: () -> Unit = {},
    onProfileClick: () -> Unit = {},
    onSignInClick: () -> Unit = {},
    onSignUpClick: () -> Unit = {}
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(BgDark)
            // Top + sides: status bar and display cutout (landscape
            // large screens); bottom inset is the bottom bar's job.
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Logo mark doubles as the menu button (concept A header).
        Box(
            modifier = Modifier
                .size(48.dp)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = "Menu"
                }
                .clickable(onClick = onMenuClick),
            contentAlignment = Alignment.Center
        ) {
            Surface(color = MintPrimary, shape = RoundedCornerShape(11.dp), modifier = Modifier.size(36.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = LiterateIcons.MenuBook,
                        contentDescription = null,
                        tint = OnMintPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(4.dp))

        Column {
            Text(
                text = "Literate",
                color = TextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                letterSpacing = (-0.2).sp
            )
            Text(
                text = "Midnight Library",
                color = MintPrimary,
                fontWeight = FontWeight.Medium,
                fontSize = 11.sp
            )
        }

        Spacer(modifier = Modifier.weight(1f))

        Box(
            modifier = Modifier
                .size(48.dp)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = "Search"
                }
                .clickable(onClick = onSearchClick),
            contentAlignment = Alignment.Center
        ) {
            Surface(color = CardDark, shape = CircleShape, modifier = Modifier.size(36.dp), border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = null,
                        tint = TextPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        if (isLoggedIn) {
            Spacer(modifier = Modifier.width(8.dp))
            val avatarBitmap = produceState<androidx.compose.ui.graphics.ImageBitmap?>(initialValue = null, userAvatarImagePath) {
                value = if (userAvatarImagePath.isNotBlank()) {
                    withContext(Dispatchers.IO) { decodeLocalImageDownsampled(userAvatarImagePath, 128) }
                } else null
            }.value
            Surface(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .size(34.dp)
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        contentDescription = "Profil"
                    }
                    .clickable(onClick = onProfileClick),
                color = Color(userAvatarColor),
                shape = CircleShape
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (avatarBitmap != null) {
                        Image(
                            bitmap = avatarBitmap,
                            contentDescription = "Foto Profil",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Text(
                            text = userAvatarText,
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        } else {
            TextButton(
                onClick = onSignInClick,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "Sign in",
                    color = TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp,
                    maxLines = 1,
                    softWrap = false
                )
            }

            Spacer(modifier = Modifier.width(2.dp))

            // Compact visual pill (36dp) inside a 48dp touch target.
            Box(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .semantics(mergeDescendants = true) { role = Role.Button }
                    .clickable(onClick = onSignUpClick),
                contentAlignment = Alignment.Center
            ) {
                Surface(color = MintPrimary, shape = RoundedCornerShape(11.dp)) {
                    Text(
                        text = "Sign up",
                        color = OnMintPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp)
                    )
                }
            }
        }
    }
}

enum class NavigationTab {
    BERANDA, CARI, KOMIK, PERPUSTAKAAN, PROFIL
}

@Composable
fun LiterateBottomBar(
    currentTab: NavigationTab,
    pagerPosition: Float = currentTab.ordinal.toFloat(),
    isSwiping: Boolean = false,
    onTabSelected: (NavigationTab) -> Unit
) {
    val tabItems = listOf(
        Triple(NavigationTab.BERANDA, "Beranda", Icons.Filled.Home to Icons.Outlined.Home),
        Triple(NavigationTab.CARI, "Novel", LiterateIcons.MenuBook to LiterateIcons.MenuBook),
        Triple(NavigationTab.KOMIK, "Komik", LiterateIcons.ComicPanels to LiterateIcons.ComicPanels),
        Triple(NavigationTab.PERPUSTAKAAN, "Pustaka", LiterateIcons.Bookmark to LiterateIcons.BookmarkBorder),
        Triple(NavigationTab.PROFIL, "Profil", Icons.Filled.Person to Icons.Outlined.Person)
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SurfaceDark)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
    ) {
        HorizontalDivider(color = DividerDark, thickness = 0.5.dp)
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val slotWidth = maxWidth / tabItems.size
            val clampedTarget = pagerPosition.coerceIn(0f, (tabItems.size - 1).toFloat())
            val indicatorAnim = remember { androidx.compose.animation.core.Animatable(clampedTarget) }
            LaunchedEffect(clampedTarget, isSwiping) {
                if (isSwiping) {
                    indicatorAnim.snapTo(clampedTarget)
                } else {
                    indicatorAnim.animateTo(
                        targetValue = clampedTarget,
                        animationSpec = androidx.compose.animation.core.tween(
                            durationMillis = 180,
                            easing = androidx.compose.animation.core.FastOutSlowInEasing
                        )
                    )
                }
            }
            val effectivePos = indicatorAnim.value
            val indicatorWidth = 36.dp
            val indicatorOffset = (slotWidth * effectivePos) + (slotWidth - indicatorWidth) / 2f

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                tabItems.forEachIndexed { idx, (tab, label, icons) ->
                    val fraction = (1f - abs(effectivePos - idx)).coerceIn(0f, 1f)
                    BottomNavItem(
                        label = label,
                        selectionFraction = fraction,
                        selectedIcon = icons.first,
                        unselectedIcon = icons.second,
                        modifier = Modifier.weight(1f),
                        onClick = { onTabSelected(tab) }
                    )
                }
            }
        }
    }
}

@Composable
private fun BottomNavItem(
    label: String,
    selectionFraction: Float,
    selectedIcon: androidx.compose.ui.graphics.vector.ImageVector,
    unselectedIcon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val activeColor = androidx.compose.ui.graphics.lerp(TextMuted, MintPrimary, selectionFraction)
    val isSelected = selectionFraction >= 0.5f
    Column(
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics(mergeDescendants = true) {
                role = Role.Tab
                selected = isSelected
            }
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .width(52.dp)
                .height(28.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(MintPrimary.copy(alpha = 0.18f * selectionFraction)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (isSelected) selectedIcon else unselectedIcon,
                contentDescription = label,
                tint = activeColor,
                modifier = Modifier.size(21.dp)
            )
        }
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = label,
            color = activeColor,
            fontSize = 11.sp,
            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1
        )
    }
}

@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailingText: String? = null,
    onTrailingClick: (() -> Unit)? = null
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(18.dp)
                    .background(MintPrimary, RoundedCornerShape(2.dp))
            )
            Spacer(modifier = Modifier.width(9.dp))
            Text(
                text = title,
                color = TextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.2).sp
            )
        }
        if (trailingText != null && onTrailingClick != null) {
            Text(
                text = trailingText,
                // CyanAccent, not MintPrimary: mint on the LIGHT
                // background is below 4.5:1 (CodeAnt review).
                color = CyanAccent,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .semantics(mergeDescendants = true) { role = Role.Button }
                    .heightIn(min = 48.dp)
                    .clickable(onClick = onTrailingClick)
                    .padding(horizontal = 4.dp)
                    .wrapContentHeight(Alignment.CenterVertically)
            )
        }
    }
}

@Composable
fun StarDisplay(
    rating: Double,
    maxStars: Int = 5,
    starSize: Dp = 13.dp
) {
    Row(
        // Stars are decorative individually; the rating value is
        // announced once for the whole row.
        modifier = Modifier.semantics(mergeDescendants = true) {
            contentDescription = "Rating $rating dari $maxStars"
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        for (i in 1..maxStars) {
            val filled = rating >= i
            Icon(
                imageVector = if (filled) LiterateIcons.StarRounded else LiterateIcons.StarBorder,
                contentDescription = null,
                tint = if (filled) GoldStar else TextMuted,
                modifier = Modifier.size(starSize)
            )
        }
    }
}

@Composable
fun RatingPill(
    rating: Double,
    starSize: Dp = 12.dp,
    fontSize: Int = 11
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = LiterateIcons.StarRounded,
            contentDescription = null,
            tint = if (rating > 0.0) GoldStar else TextMuted,
            modifier = Modifier.size(starSize)
        )
        Spacer(modifier = Modifier.width(3.dp))
        Text(
            text = if (rating > 0.0) "$rating" else "Baru",
            color = if (rating > 0.0) TextPrimary else TextMuted,
            fontSize = fontSize.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

/**
 * Midnight Library chip: compact visual pill (~34dp) inside a
 * 48dp touch target, same pattern as Beranda's genre row.
 * Tall 48dp filled blocks dominated the tab screens; the pill
 * keeps hierarchy while the wrapper keeps accessibility.
 */
@Composable
fun MidnightChip(
    label: String,
    selected: Boolean,
    contentDescription: String,
    role: Role = Role.RadioButton,
    stateDescription: String? = null,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .semantics(mergeDescendants = true) {
                this.contentDescription = contentDescription
                this.role = role
                if (role == Role.RadioButton || role == Role.Tab) {
                    this.selected = selected
                }
                if (stateDescription != null) {
                    this.stateDescription = stateDescription
                }
            }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            color = if (selected) MintPrimary else CardDark,
            shape = RoundedCornerShape(10.dp),
            border = if (selected) null else
                androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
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

/** Serif tab title + mint rule, matching Beranda's greeting hierarchy. */
@Composable
fun TabScreenTitle(title: String, subtitle: String? = null) {
    Text(
        text = title,
        color = TextPrimary,
        fontFamily = FontFamily.Serif,
        fontSize = 26.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.3).sp
    )
    Spacer(modifier = Modifier.height(6.dp))
    Box(
        modifier = Modifier
            .width(28.dp)
            .height(3.dp)
            .background(MintPrimary, RoundedCornerShape(2.dp))
    )
    if (subtitle != null) {
        Spacer(modifier = Modifier.height(8.dp))
        Text(text = subtitle, color = TextSecondary, fontSize = 13.sp)
    }
}

/** One search-field style for Novel/Komik/Global search. */
@Composable
fun MidnightSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    contentDescription: String,
    modifier: Modifier = Modifier
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = {
            Text(
                text = placeholder,
                color = TextMuted,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        leadingIcon = {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = contentDescription,
                tint = MintPrimary,
                modifier = Modifier.size(20.dp)
            )
        },
        trailingIcon = if (value.isNotEmpty()) {
            {
                IconButton(onClick = { onValueChange("") }) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Hapus pencarian",
                        tint = TextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        } else null,
        modifier = modifier,
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = InputBg,
            unfocusedContainerColor = CardDark,
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary,
            focusedBorderColor = MintPrimary,
            unfocusedBorderColor = CardBorder,
            cursorColor = MintPrimary
        ),
        shape = RoundedCornerShape(14.dp),
        singleLine = true
    )
}
