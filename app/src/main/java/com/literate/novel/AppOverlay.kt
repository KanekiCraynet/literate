package com.literate.novel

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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.literate.novel.data.ComicItem
import com.literate.novel.data.Novel
import com.literate.novel.ui.screens.*
import com.literate.novel.ui.theme.BgDark

/**
 * Overlay routing key: detail screens win over sub-screens,
 * global search has its own visibility layer and no key.
 * Extracted from LiterateApp unchanged.
 */
internal fun overlayKey(
    detailNovelId: String?,
    detailComicId: String?,
    currentSubScreen: AppSubScreen
): String = when {
    detailNovelId != null -> "novel_${detailNovelId}"
    detailComicId != null -> "comic_${detailComicId}"
    currentSubScreen != AppSubScreen.NONE &&
        currentSubScreen != AppSubScreen.GLOBAL_SEARCH ->
        "sub_${currentSubScreen.name}"
    else -> ""
}

/**
 * Global search layer, extracted from LiterateApp. Query/scope
 * state stays owned by the caller; slide/fade spec unchanged.
 */
@Composable
internal fun GlobalSearchOverlay(
    visible: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    scopeFilter: String,
    onScopeFilterChange: (String) -> Unit,
    onBackClick: () -> Unit,
    onNovelClick: (String) -> Unit,
    onComicClick: (String) -> Unit
) {
    androidx.compose.animation.AnimatedVisibility(
        visible = visible,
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
                query = query,
                onQueryChange = onQueryChange,
                scopeFilter = scopeFilter,
                onScopeFilterChange = onScopeFilterChange,
                onBackClick = onBackClick,
                onNovelClick = onNovelClick,
                onComicClick = onComicClick
            )
        }
    }
}

/**
 * Detail/sub-screen overlay with its push/pop transition,
 * extracted from LiterateApp. Navigation state stays owned by
 * the caller and arrives as callbacks; the view key (not live
 * state) still selects the outgoing composition's screen.
 */
@Composable
internal fun AppOverlayContent(
    activeOverlayKey: String,
    detailComicId: String?,
    showMessage: (String) -> Unit,
    onCloseSubScreen: () -> Unit,
    onNovelClick: (String) -> Unit,
    onCloseNovel: () -> Unit,
    onReadNovelChapter: (String, Int) -> Unit,
    onRateNow: (Novel) -> Unit,
    onBookmarkNovel: (Novel) -> Unit,
    onCloseComic: () -> Unit,
    onReadComicChapter: (String, Int) -> Unit,
    onBookmarkComic: (ComicItem) -> Unit
) {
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
                        onBackClick = onCloseSubScreen,
                        onShowMessage = showMessage
                    )
                }
            }
            viewKey == "sub_${AppSubScreen.EDIT_PROFIL.name}" -> {
                Box(modifier = Modifier.fillMaxSize().background(BgDark)) {
                    EditProfilScreen(
                        onBackClick = onCloseSubScreen,
                        onShowMessage = showMessage
                    )
                }
            }
            viewKey == "sub_${AppSubScreen.NOTIFIKASI.name}" -> {
                Box(modifier = Modifier.fillMaxSize().background(BgDark)) {
                    NotifikasiScreen(
                        onBackClick = onCloseSubScreen,
                        onShowMessage = showMessage
                    )
                }
            }
            viewKey == "sub_${AppSubScreen.PRIVASI.name}" -> {
                Box(modifier = Modifier.fillMaxSize().background(BgDark)) {
                    PrivasiScreen(
                        onBackClick = onCloseSubScreen,
                        onShowMessage = showMessage
                    )
                }
            }
            viewKey == "sub_${AppSubScreen.BANTUAN.name}" -> {
                Box(modifier = Modifier.fillMaxSize().background(BgDark)) {
                    BantuanScreen(
                        onBackClick = onCloseSubScreen,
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
                        onBackClick = onCloseNovel,
                        onNovelClick = onNovelClick,
                        onReadChapter = onReadNovelChapter,
                        onRateNowClick = onRateNow,
                        onBookmarkClick = onBookmarkNovel,
                        onShowMessage = showMessage
                    )
                }
            }
            viewKey.startsWith("comic_") && detailComicId != null -> {
                Box(modifier = Modifier.fillMaxSize().background(BgDark)) {
                    ComicDetailScreen(
                        comicId = detailComicId!!,
                        onBackClick = onCloseComic,
                        onReadChapter = onReadComicChapter,
                        onBookmarkClick = onBookmarkComic,
                        onShowMessage = showMessage
                    )
                }
            }
        }
    }
}
