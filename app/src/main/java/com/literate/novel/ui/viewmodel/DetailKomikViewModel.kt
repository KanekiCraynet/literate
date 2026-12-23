package com.literate.novel.ui.viewmodel

import androidx.lifecycle.ViewModel
import com.literate.novel.data.BookshelfType
import com.literate.novel.data.ComicItem
import com.literate.novel.data.ComicRepository
import com.literate.novel.data.GuestStorage
import com.literate.novel.data.NovelRepository
import com.literate.novel.data.ReaderScrollPosition

/**
 * Seam for the comic detail screen in the singleton-to-ViewModel
 * migration (see docs/architecture.md, "UI state pattern"),
 * following KomikViewModel for the catalog. The detail reads are
 * Compose snapshot state in the legacy repository; reading them
 * through these seam methods during composition subscribes the
 * caller exactly as the direct reads did, so recomposition
 * behaviour (including the age-gate unlock re-read) is unchanged.
 * No per-comic state is held here: every call is keyed by comic
 * id, so the Activity-scoped instance cannot leak one comic's
 * detail into another's screen. Defaults are the strangler
 * transition, not the target shape.
 */
class DetailKomikViewModel(
    private val loadDetail: suspend (String) -> ComicItem? =
        { ComicRepository.loadDetailIfNeeded(it) },
    private val comicById: (String) -> ComicItem? =
        { ComicRepository.getComicById(it) },
    private val detailErrorFor: (String) -> String? =
        { ComicRepository.detailError(it) },
    private val loadingDetail: (String) -> Boolean =
        { ComicRepository.isLoadingDetail(it) },
    private val bookshelfFor: (String) -> BookshelfType? =
        { ComicRepository.getComicBookshelf(it) },
    private val genreLabel: (String) -> String =
        { NovelRepository.normalizeGenreLabel(it) },
    private val scrollPosition: (String) -> ReaderScrollPosition? =
        { GuestStorage.loadComicScrollPosition(it) },
    private val reloadCatalog: suspend () -> Unit = {
        ComicRepository.loadCatalog(
            typeFilter = null,
            query = "",
            forceRefresh = true
        )
    }
) : ViewModel() {

    suspend fun loadDetailIfNeeded(comicId: String): ComicItem? =
        loadDetail(comicId)

    fun getComicById(comicId: String): ComicItem? = comicById(comicId)

    fun detailError(comicId: String): String? = detailErrorFor(comicId)

    fun isLoadingDetail(comicId: String): Boolean =
        loadingDetail(comicId)

    fun getComicBookshelf(comicId: String): BookshelfType? =
        bookshelfFor(comicId)

    fun normalizeGenreLabel(raw: String): String = genreLabel(raw)

    fun loadComicScrollPosition(
        comicId: String
    ): ReaderScrollPosition? = scrollPosition(comicId)

    /** Not-found retry: force-refresh the catalog, then detail. */
    suspend fun retryLoad(comicId: String) {
        reloadCatalog()
        loadDetail(comicId)
    }
}
