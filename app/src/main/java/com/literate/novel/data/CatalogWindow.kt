package com.literate.novel.data

/**
 * Catalog display window: show 30 first, reveal 30 more per
 * "Muat lagi" tap (owner order 22 Dec 2026, replacing the
 * infinite-scroll feel). The window only limits what is
 * rendered; revealing already-loaded rows costs no network,
 * and a remote page is fetched only once the window reaches
 * the end of the loaded rows.
 */
internal const val CATALOG_PAGE_SIZE = 30

class CatalogWindow {
    /**
     * Next window after one tap. Anchored to the loaded count
     * so a tap never reveals more than [CATALOG_PAGE_SIZE] new rows,
     * even when the previous window overshot the loaded rows
     * and a remote page lands in between.
     */
    fun next(current: Int, loadedCount: Int): Int =
        minOf(current, loadedCount) + CATALOG_PAGE_SIZE

    fun hasMore(visibleLimit: Int, loadedCount: Int, hasRemoteMore: Boolean): Boolean =
        visibleLimit < loadedCount || hasRemoteMore

    /** True when the next tap must fetch instead of just revealing. */
    fun needsFetch(visibleLimit: Int, loadedCount: Int): Boolean =
        visibleLimit >= loadedCount
}
