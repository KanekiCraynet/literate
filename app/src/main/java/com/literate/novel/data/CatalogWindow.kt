package com.literate.novel.data

/**
 * Catalog display window: show 30 first, reveal 30 more per
 * "Muat lagi" tap (owner order 22 Dec 2026, replacing the
 * infinite-scroll feel). The window only limits what is
 * rendered; revealing already-loaded rows costs no network,
 * and a remote page is fetched only once the window reaches
 * the end of the loaded rows.
 */
object CatalogWindow {
    const val PAGE_SIZE = 30

    fun next(current: Int): Int = current + PAGE_SIZE

    fun hasMore(visibleLimit: Int, loadedCount: Int, hasRemoteMore: Boolean): Boolean =
        visibleLimit < loadedCount || hasRemoteMore

    /** True when the next tap must fetch instead of just revealing. */
    fun needsFetch(visibleLimit: Int, loadedCount: Int): Boolean =
        visibleLimit >= loadedCount
}
