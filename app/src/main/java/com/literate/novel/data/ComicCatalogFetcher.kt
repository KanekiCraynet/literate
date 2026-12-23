package com.literate.novel.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Provider fan-out for one catalog page, extracted from
 * ComicRepository. Source set per type filter, timeouts,
 * interleave order, and the adult sources merging beside the
 * fast ones (age gate checked here, generation guard stays in
 * the repository) are unchanged. A null result means the
 * request was superseded mid-fetch and the caller must drop
 * the page, exactly as the old early return did. Owned by
 * ComicRepository.
 */
internal class ComicCatalogFetcher(
    private val repoScope: CoroutineScope,
    private val rules: ComicCatalogRules
) {

    internal class Result(
        val fetched: List<ComicItem>,
        val adultDeferred: Deferred<List<ComicItem>>?
    )

    suspend fun fetch(
        typeFilter: ComicType?,
        reset: Boolean,
        pagesToFetch: List<Int>,
        currentPage: Int,
        isCurrent: () -> Boolean
    ): Result? {
        // Adult sources run beside the fast ones and merge in
        // when they land: awaiting MangaSusuku (6s cap) and
        // nhentai (4s) before publishing anything kept the whole
        // catalog spinner up for the slowest source.
        var adultDeferred: kotlinx.coroutines.Deferred<List<ComicItem>>? = null
        val fetched = if (typeFilter == ComicType.WEBTOON) {
            val wtPage = if (reset) 1 else rules.catalogSubPage(currentPage)
            val results = coroutineScope {
                val sg = async { withTimeoutOrNull(2200L) { ShinigamiApi.fetchCatalog(typeFilter, page = wtPage) }.orEmpty() }
                val wt = async { WebtoonsIdApi.fetchCatalog(page = wtPage, query = "") }
                val km = pagesToFetch.map { p ->
                    async { BacaKomikApi.fetchCatalog(typeFilter, page = p) }
                }
                val ki = async { KomikIndoApi.fetchCatalog(typeFilter, page = wtPage) }
                val ky = async { withTimeoutOrNull(2500L) { KiryuuApi.fetchCatalog(typeFilter, page = wtPage) }.orEmpty() }
                val ik = async { withTimeoutOrNull(2500L) { IkiruApi.fetchCatalog(typeFilter, page = wtPage) }.orEmpty() }
                listOf(sg.await(), wt.await(), km.awaitAll().flatten(), ki.await(), ky.await(), ik.await())
            }
            if (!isCurrent()) { adultDeferred?.cancel(); return null }
            results[0] + results[1] + results[2] + results[3] + results[4] + results[5]
        } else if (typeFilter == null && reset) {
            if (AgeGate.isAdult()) {
                adultDeferred = repoScope.async {
                    val ms = async {
                        withTimeoutOrNull(6000L) { MangaSusukuApi.fetchCatalog(page = 1) }.orEmpty()
                    }
                    val nh = async {
                        withTimeoutOrNull(4000L) { NHentaiApi.fetchCatalog(page = 1) }.orEmpty()
                    }
                    interleaveSources(listOf(ms.await(), nh.await()))
                }
            }
            val results = coroutineScope {
                val sg = async { withTimeoutOrNull(2200L) { ShinigamiApi.fetchCatalog(null, page = 1) }.orEmpty() }
                val wt = async { WebtoonsIdApi.fetchCatalog(page = 1, query = "") }
                val km = pagesToFetch.map { p ->
                    async { BacaKomikApi.fetchCatalog(null, page = p) }
                }
                val ki = async { KomikIndoApi.fetchCatalog(null, page = 1) }
                val ky = async { withTimeoutOrNull(2500L) { KiryuuApi.fetchCatalog(null, page = 1) }.orEmpty() }
                val ik = async { withTimeoutOrNull(2500L) { IkiruApi.fetchCatalog(null, page = 1) }.orEmpty() }
                val md = async { withTimeoutOrNull(2200L) { MangaDexApi.searchComics("", ComicType.MANGA, page = 1) }.orEmpty() }
                listOf(sg.await(), wt.await(), km.awaitAll().flatten(), ki.await(), md.await(), ky.await(), ik.await())
            }
            if (!isCurrent()) { adultDeferred?.cancel(); return null }
            interleaveSources(listOf(results[0], results[3], results[5], results[6], results[2], results[1], results[4]))
        } else {
            val subPage = rules.catalogSubPage(currentPage)
            if ((typeFilter == ComicType.MANGA || typeFilter == null) &&
                AgeGate.isAdult()
            ) {
                adultDeferred = repoScope.async {
                    val ms = async {
                        withTimeoutOrNull(6000L) {
                            MangaSusukuApi.fetchCatalog(page = subPage)
                        }.orEmpty()
                    }
                    val nh = async {
                        withTimeoutOrNull(4000L) {
                            NHentaiApi.fetchCatalog(page = subPage)
                        }.orEmpty()
                    }
                    interleaveSources(listOf(ms.await(), nh.await()))
                }
            }
            val results = coroutineScope {
                val sg = async { withTimeoutOrNull(2200L) { ShinigamiApi.fetchCatalog(typeFilter, page = subPage) }.orEmpty() }
                val ki = async { KomikIndoApi.fetchCatalog(typeFilter, page = subPage) }
                val ky = async { withTimeoutOrNull(2500L) { KiryuuApi.fetchCatalog(typeFilter, page = subPage) }.orEmpty() }
                val ik = async { withTimeoutOrNull(2500L) { IkiruApi.fetchCatalog(typeFilter, page = subPage) }.orEmpty() }
                val km = pagesToFetch.map { p ->
                    async { BacaKomikApi.fetchCatalog(typeFilter, page = p) }
                }
                val md = async {
                    if (typeFilter == ComicType.MANGA || typeFilter == null) {
                        withTimeoutOrNull(2200L) { MangaDexApi.searchComics("", typeFilter, page = subPage) }.orEmpty()
                    } else emptyList()
                }
                listOf(sg.await(), ki.await(), ky.await(), ik.await(), km.awaitAll().flatten(), md.await())
            }
            if (!isCurrent()) { adultDeferred?.cancel(); return null }
            interleaveSources(results)
        }
        return Result(fetched, adultDeferred)
    }

    /** Round-robin merge so every source shows on the first screen. */
    internal fun interleaveSources(lists: List<List<ComicItem>>): List<ComicItem> {
        val out = ArrayList<ComicItem>(lists.sumOf { it.size })
        var i = 0
        while (true) {
            var added = false
            for (list in lists) {
                if (i < list.size) { out.add(list[i]); added = true }
            }
            if (!added) break
            i++
        }
        return out
    }
}
