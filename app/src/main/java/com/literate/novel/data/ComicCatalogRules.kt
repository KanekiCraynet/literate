package com.literate.novel.data

/**
 * Pure catalog pagination/TTL/age-gate merge rules, extracted
 * from ComicRepository. No state, no I/O: the same inputs give
 * the same merge/reuse decision, so pagination stops, catalog
 * TTL reuse, and the adult-generation guard stay unit-testable
 * without the repository singleton. Owned by ComicRepository.
 */
internal class ComicCatalogRules {

    internal data class CatalogPageMerge(
        val items: List<ComicItem>,
        val hasMore: Boolean
    )

    /**
     * Merge one fetched page. Pagination stops when a page adds
     * nothing new — empty, or entirely duplicates of what is already
     * shown (a source ignoring its page parameter returns page 1
     * forever). The old code set hasMore=true for any non-empty
     * fetch, so duplicate pages paginated without end.
     */
    internal fun mergeCatalogPage(
        existing: List<ComicItem>,
        fetched: List<ComicItem>,
        reset: Boolean
    ): CatalogPageMerge {
        val seen = if (reset) HashSet() else existing.map { it.id }.toHashSet()
        val uniqueNew = fetched.filter { seen.add(it.id) }
        return CatalogPageMerge(
            items = if (reset) uniqueNew else existing + uniqueNew,
            hasMore = uniqueNew.isNotEmpty()
        )
    }

    /**
     * Pagination decision after a progressive publish: the
     * onProgress merges already appended this page's rows, so
     * the final merge sees only duplicates and its hasMore
     * reads false, stranding every later page. More pages
     * exist when the fetch brought anything the pre-fetch
     * list did not already hold; a duplicate-only page (a
     * source ignoring its page parameter) still stops.
     */
    internal fun hasMoreAfterProgressive(
        preFetchIds: Set<String>,
        fetched: List<ComicItem>
    ): Boolean = fetched.any { it.id !in preFetchIds }

    /**
     * Page for the single-page providers, derived from the
     * BacaKomik page counter (reset fetches 1..4, each append adds
     * 3): appends at currentPage 4/7/10 map to provider pages
     * 2/3/4. The old Webtoon formula (currentPage/4+1) repeated
     * page 2 on consecutive appends, which the duplicate-page stop
     * would read as the end of the catalog.
     */
    internal fun catalogSubPage(currentPage: Int): Int =
        maxOf(1, (currentPage + 2) / 3)

    /** TTL reuse decision: only a stamped success may be reused. */
    internal fun shouldReuseCatalog(
        key: String,
        lastKey: String,
        hasItems: Boolean,
        lastSuccessAtMs: Long,
        nowMs: Long
    ): Boolean = key == lastKey && hasItems &&
        nowMs - lastSuccessAtMs <= 30 * 60 * 1000L

    /**
     * Catalog identity includes the age-gate state: unlocking used
     * to leave the locked catalog "fresh" for the rest of its
     * 30-minute TTL, so adult sources never appeared until a manual
     * refresh. A different key also keeps the adult catalog cache
     * separate from the locked one.
     */
    internal fun catalogKey(
        typeFilter: ComicType?,
        query: String,
        genre: String,
        status: String,
        adultUnlocked: Boolean
    ): String = "${typeFilter?.name ?: "ALL"}|${query.trim()}|$genre|$status" +
        "|adult=$adultUnlocked"

    /** Adult merge applies only to the catalog generation that asked. */
    internal fun shouldApplyAdultCatalog(
        capturedGeneration: Int,
        currentGeneration: Int,
        capturedKey: String,
        currentKey: String,
        adultUnlocked: Boolean
    ): Boolean = adultUnlocked &&
        capturedGeneration == currentGeneration && capturedKey == currentKey

    /** Detail chapters refresh after this long instead of never. */
    val DETAIL_TTL_MS = 6L * 60 * 60 * 1000

    internal fun shouldRefreshDetail(
        hasChapters: Boolean,
        loadedAtMs: Long,
        nowMs: Long
    ): Boolean = !hasChapters || loadedAtMs <= 0L ||
        nowMs - loadedAtMs >= DETAIL_TTL_MS
}
