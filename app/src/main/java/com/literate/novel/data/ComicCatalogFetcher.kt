package com.literate.novel.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Provider fan-out for one catalog page, extracted from
 * ComicRepository. Source set per type filter, interleave
 * order, and the adult sources merging beside the fast ones
 * (generation guard stays in the repository) are unchanged. A null result means the request
 * was superseded mid-fetch and the caller must drop the page,
 * exactly as the old early return did. Owned by
 * ComicRepository.
 *
 * Every source is time-capped (Webtoons/BacaKomik/KomikIndo
 * previously had no cap, so one hung source held the whole
 * catalog) and each completion publishes progressively via
 * [fetch]'s onProgress: the slowest source no longer blocks
 * first paint. A source that throws or times out contributes
 * an empty list instead of failing the page.
 */
internal class ComicCatalogFetcher(
    private val repoScope: CoroutineScope,
    private val rules: ComicCatalogRules
) {

    internal class Result(
        val fetched: List<ComicItem>,
        val adultDeferred: Deferred<AdultResult>?
    )

    /**
     * Adult rows plus whether every adult source answered: a
     * failed/timed-out source is an empty shelf for display, but
     * the catalog must stay eligible for retry instead of being
     * stamped fresh and cached without that source.
     */
    internal class AdultResult(
        val items: List<ComicItem>,
        val complete: Boolean
    )

    private fun capped(
        timeoutMs: Long,
        fetch: suspend () -> List<ComicItem>
    ): suspend () -> List<ComicItem> = {
        withTimeoutOrNull(timeoutMs) { fetch() }.orEmpty()
    }

    /**
     * Run [sources] (listed in publish order) concurrently;
     * after each completion except the last, [onProgress]
     * receives the normalized merge of everything landed so far.
     * Callback invocations are serialized in completion order.
     */
    private suspend fun fetchSources(
        sources: List<suspend () -> List<ComicItem>>,
        interleave: Boolean,
        isCurrent: () -> Boolean,
        onProgress: (List<ComicItem>) -> Unit
    ): List<ComicItem> = coroutineScope {
        val slots = arrayOfNulls<List<ComicItem>>(sources.size)
        val lock = Any()
        var completed = 0
        fun mergeLanded(): List<ComicItem> {
            val landed = slots.filterNotNull()
            val merged = if (interleave) {
                interleaveSources(landed)
            } else {
                landed.flatten()
            }
            return normalizeComics(merged)
        }
        sources.mapIndexed { index, source ->
            async {
                val result = try {
                    source()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    com.literate.novel.core.AppLog
                        .swallowed("ComicCatalogFetcher", e)
                    emptyList()
                }
                synchronized(lock) {
                    slots[index] = result
                    completed++
                    if (completed < sources.size && isCurrent()) {
                        onProgress(mergeLanded())
                    }
                }
                result
            }
        }.awaitAll()
        mergeLanded()
    }

    suspend fun fetch(
        typeFilter: ComicType?,
        reset: Boolean,
        pagesToFetch: List<Int>,
        currentPage: Int,
        isCurrent: () -> Boolean,
        onProgress: (List<ComicItem>) -> Unit = {}
    ): Result? {
        // Adult sources run beside the fast ones and merge in
        // when they land: awaiting MangaSusuku (6s cap) and
        // nhentai (4s) before publishing anything kept the whole
        // catalog spinner up for the slowest source.
        var adultDeferred: Deferred<AdultResult>? = null
        fun adultSources(
            page: Int,
            typeFilter: ComicType? = null
        ): Deferred<AdultResult> =
            repoScope.async {
                // MangaSusuku/nhentai are manga shelves;
                // DoujinDesu also carries manhwa, so a
                // Manhwa catalog fetches DoujinDesu only.
                // Each source reports rows to completeness: a
                // timeout/failure is an empty shelf for display
                // but leaves the catalog incomplete for retry.
                val ms = async {
                    if (typeFilter == ComicType.MANHWA) {
                        emptyList<ComicItem>() to true
                    } else {
                        withTimeoutOrNull(6000L) {
                            MangaSusukuApi.fetchCatalog(page = page)
                        }?.let { it to true }
                            ?: (emptyList<ComicItem>() to false)
                    }
                }
                val nh = async {
                    if (typeFilter == ComicType.MANHWA) {
                        emptyList<ComicItem>() to true
                    } else {
                        withTimeoutOrNull(4000L) {
                            NHentaiApi.fetchCatalog(page = page)
                        }?.let { it to true }
                            ?: (emptyList<ComicItem>() to false)
                    }
                }
                val dd = async {
                    // DoujinDesu throws on transport/parse failure
                    // (search must mark it partial); in the catalog
                    // that failure is just an empty shelf and must
                    // not drop the adult rows that did land.
                    try {
                        withTimeoutOrNull(5000L) {
                            DoujinDesuApi.filterByType(
                                DoujinDesuApi.fetchCatalog(
                                    typeFilter, page = page
                                ),
                                typeFilter
                            )
                        }?.let { it to true }
                            ?: (emptyList<ComicItem>() to false)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        com.literate.novel.core.AppLog
                            .swallowed("ComicCatalogFetcher", e)
                        emptyList<ComicItem>() to false
                    }
                }
                val (msRows, msComplete) = ms.await()
                val (nhRows, nhComplete) = nh.await()
                val (ddRows, ddComplete) = dd.await()
                AdultResult(
                    interleaveSources(listOf(msRows, nhRows, ddRows)),
                    msComplete && nhComplete && ddComplete
                )
            }
        // BacaKomik pages are one publish slot, fetched in
        // parallel and concatenated in page order as before.
        fun bacaKomik(
            filter: ComicType?
        ): suspend () -> List<ComicItem> = {
            coroutineScope {
                pagesToFetch.map { page ->
                    async {
                        withTimeoutOrNull(3000L) {
                            BacaKomikApi.fetchCatalog(filter, page = page)
                        }.orEmpty()
                    }
                }.awaitAll().flatten()
            }
        }
        val fetched = if (typeFilter == ComicType.WEBTOON) {
            val wtPage = if (reset) 1 else rules.catalogSubPage(currentPage)
            // Publish order = concatenation order, as before.
            val result = fetchSources(
                sources = listOf(
                    capped(2200L) {
                        ShinigamiApi.fetchCatalog(typeFilter, page = wtPage)
                    },
                    capped(3000L) {
                        WebtoonsIdApi.fetchCatalog(page = wtPage, query = "")
                    },
                    bacaKomik(typeFilter),
                    capped(3000L) {
                        KomikIndoApi.fetchCatalog(typeFilter, page = wtPage)
                    },
                    capped(2500L) {
                        KiryuuApi.fetchCatalog(typeFilter, page = wtPage)
                    },
                    capped(2500L) {
                        IkiruApi.fetchCatalog(typeFilter, page = wtPage)
                    }
                ),
                interleave = false,
                isCurrent = isCurrent,
                onProgress = onProgress
            )
            if (!isCurrent()) { adultDeferred?.cancel(); return null }
            result
        } else if (typeFilter == null && reset) {
            adultDeferred = adultSources(1)
            // Publish order = old interleave order.
            val result = fetchSources(
                sources = listOf(
                    capped(2200L) {
                        ShinigamiApi.fetchCatalog(null, page = 1)
                    },
                    capped(3000L) {
                        KomikIndoApi.fetchCatalog(null, page = 1)
                    },
                    capped(2500L) {
                        KiryuuApi.fetchCatalog(null, page = 1)
                    },
                    capped(2500L) {
                        IkiruApi.fetchCatalog(null, page = 1)
                    },
                    bacaKomik(null),
                    capped(3000L) {
                        WebtoonsIdApi.fetchCatalog(page = 1, query = "")
                    }
                ),
                interleave = true,
                isCurrent = isCurrent,
                onProgress = onProgress
            )
            if (!isCurrent()) { adultDeferred?.cancel(); return null }
            result
        } else {
            val subPage = rules.catalogSubPage(currentPage)
            if (typeFilter == ComicType.MANGA ||
                typeFilter == ComicType.MANHWA || typeFilter == null
            ) {
                adultDeferred = adultSources(subPage, typeFilter)
            }
            val result = fetchSources(
                sources = listOf(
                    capped(2200L) {
                        ShinigamiApi.fetchCatalog(typeFilter, page = subPage)
                    },
                    capped(3000L) {
                        KomikIndoApi.fetchCatalog(typeFilter, page = subPage)
                    },
                    capped(2500L) {
                        KiryuuApi.fetchCatalog(typeFilter, page = subPage)
                    },
                    capped(2500L) {
                        IkiruApi.fetchCatalog(typeFilter, page = subPage)
                    },
                    bacaKomik(typeFilter)
                ),
                interleave = true,
                isCurrent = isCurrent,
                onProgress = onProgress
            )
            if (!isCurrent()) { adultDeferred?.cancel(); return null }
            result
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
