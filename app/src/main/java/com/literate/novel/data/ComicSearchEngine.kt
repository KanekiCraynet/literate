package com.literate.novel.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.literate.novel.core.AppLog
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Provider payload failure for search callers. Catalog callers
 * keep the historical empty-list contract; search opts in so a
 * failed provider marks the outcome partial instead of caching
 * its empty list as a successful no-match.
 */
internal fun providerFailure(
    provider: String,
    failOnError: Boolean
): List<ComicItem> =
    if (failOnError) {
        throw IllegalStateException("$provider request failed")
    } else {
        emptyList()
    }

/** Ranked rows plus whether every bounded provider answered;
 * partial results may display but must not cache as complete. */
data class ComicSearchOutcome(
    val items: List<ComicItem>,
    val complete: Boolean
)

/**
 * Ranked comic search across providers, extracted from
 * ComicRepository. Stateless apart from the register callback
 * that publishes results into the repository lookup; provider
 * fan-out, timeouts, adult sources, and ranking are unchanged.
 * Owned by ComicRepository.
 */
internal class ComicSearchEngine(
    private val registerComics: (List<ComicItem>) -> Unit
) {

    suspend fun searchComicsRanked(
        query: String,
        typeFilter: ComicType? = null
    ): List<ComicItem> =
        searchComicsRankedOutcome(query, typeFilter).items

    suspend fun searchComicsRankedOutcome(
        query: String,
        typeFilter: ComicType? = null
    ): ComicSearchOutcome = withContext(Dispatchers.Default) {
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            return@withContext ComicSearchOutcome(emptyList(), true)
        }
        val partial = AtomicBoolean(false)

        var variants = SearchAliasHelper.getCuratedAliases(trimmed)
        val primaryQuery = variants.firstOrNull() ?: trimmed

        // Shared deadline inside the global-search caller's
        // 3.2 s limit: the alias fallback must not start only
        // after a slow adult source has eaten the budget.
        val deadlineNanos = System.nanoTime() + 3_000_000_000L
        fun remainingMs(): Long =
            ((deadlineNanos - System.nanoTime()) / 1_000_000L)
                .coerceAtLeast(0L)

        val rawAll = coroutineScope {
            val isUmineko = primaryQuery.contains("umineko", ignoreCase = true) ||
                trimmed.contains("umineko", ignoreCase = true)
            // Ordinary providers first, slow adult sources
            // (boundedAdult, up to 2.8 s) second: the alias
            // fallback starts as soon as the ordinary set
            // comes back empty, while adult requests still run.
            val (ordinary, adult) = when {
                isUmineko -> listOf(
                    async { bounded(partial, 2500L) { ShinigamiApi.searchComics("Umineko", typeFilter, page = 1, failOnError = true) } },
                    async { bounded(partial, 2500L) { KomikIndoApi.searchComics("Umineko", typeFilter, failOnError = true) } },
                    async { bounded(partial, 2500L) { BacaKomikApi.searchComics("Umineko", typeFilter, failOnError = true) } },
                    async { bounded(partial, 2000L) { WurmzApi.searchComics("Umineko", typeFilter, failOnError = true) } },
                ) to emptyList()
                typeFilter == ComicType.WEBTOON -> listOf(
                    async { bounded(partial, 1800L) { ShinigamiApi.searchComics(primaryQuery, typeFilter, page = 1, failOnError = true) } },
                    async { bounded(partial, 1400L) { WurmzApi.searchComics(primaryQuery, typeFilter, failOnError = true) } },
                    async { bounded(partial, 1400L) { WebtoonsIdApi.fetchCatalog(page = 1, query = primaryQuery, failOnError = true) } },
                    async { bounded(partial, 1800L) { KiryuuApi.searchComics(primaryQuery, typeFilter, failOnError = true) } }
                ) to emptyList()
                typeFilter == ComicType.MANHWA -> listOf(
                    async { bounded(partial, 1800L) { ShinigamiApi.searchComics(primaryQuery, typeFilter, page = 1, failOnError = true) } },
                    async { bounded(partial, 1400L) { WurmzApi.searchComics(primaryQuery, typeFilter, failOnError = true) } },
                    async { bounded(partial, 1400L) { KomikIndoApi.searchComics(primaryQuery, typeFilter, failOnError = true) } },
                    async { bounded(partial, 1800L) { KiryuuApi.searchComics(primaryQuery, typeFilter, failOnError = true) } },
                    async { bounded(partial, 1800L) { IkiruApi.searchComics(primaryQuery, typeFilter, failOnError = true) } }
                ) to listOf(
                    async { doujinDesuResults(primaryQuery, typeFilter, partial) }
                )
                typeFilter == ComicType.MANGA -> listOf(
                    async { bounded(partial, 1800L) { ShinigamiApi.searchComics(primaryQuery, typeFilter, page = 1, failOnError = true) } },
                    async { bounded(partial, 1400L) { KomikIndoApi.searchComics(primaryQuery, typeFilter, failOnError = true) } },
                    async { bounded(partial, 1400L) { BacaKomikApi.searchComics(primaryQuery, typeFilter, failOnError = true) } },
                    async { bounded(partial, 1800L) { KiryuuApi.searchComics(primaryQuery, typeFilter, failOnError = true) } }
                ) to listOf(
                    async { adultSourceResults(primaryQuery, susuku = true, partial) },
                    async { adultSourceResults(primaryQuery, susuku = false, partial) },
                    async { doujinDesuResults(primaryQuery, typeFilter, partial) }
                )
                else -> listOf(
                    async { bounded(partial, 1800L) { ShinigamiApi.searchComics(primaryQuery, null, page = 1, failOnError = true) } },
                    async { bounded(partial, 1800L) { WurmzApi.searchComics(primaryQuery, null, failOnError = true) } },
                    async { bounded(partial, 1800L) { KomikIndoApi.searchComics(primaryQuery, null, failOnError = true) } },
                    async { bounded(partial, 1800L) { WebtoonsIdApi.fetchCatalog(page = 1, query = primaryQuery, failOnError = true) } },
                    async { bounded(partial, 1800L) { BacaKomikApi.searchComics(primaryQuery, null, failOnError = true) } },
                    async { bounded(partial, 1800L) { KiryuuApi.searchComics(primaryQuery, null, failOnError = true) } },
                    async { bounded(partial, 1800L) { IkiruApi.searchComics(primaryQuery, null, failOnError = true) } }
                ) to listOf(
                    async { adultSourceResults(primaryQuery, susuku = true, partial) },
                    async { adultSourceResults(primaryQuery, susuku = false, partial) },
                    async { doujinDesuResults(primaryQuery, typeFilter, partial) }
                )
            }
            collectWithAliasFallback(ordinary, adult) {
                // Bounded by what is left of the shared
                // deadline, so a hanging adult source cannot
                // starve alias resolution + alternate-title
                // search out of the caller's budget.
                val resolveBudget = minOf(1000L, remainingMs() / 2)
                val resolved = if (resolveBudget > 0) {
                    // Alias resolution blocks on synchronous
                    // HTTPS too: detach it like provider calls
                    // or it holds the fallback past the budget.
                    detachedTimeout(resolveBudget) {
                        SearchAliasHelper
                            .resolveComicAliasesOutcome(trimmed)
                    }
                } else null
                // Timeout or a failed AniList fetch (503,
                // uncached) is partial: caching the empty
                // outcome as complete hid alternate titles.
                if (resolved == null || !resolved.complete) {
                    partial.set(true)
                }
                variants = resolved?.variants ?: variants
                val altQuery = variants.getOrNull(1)
                val altBudget = minOf(1200L, remainingMs())
                if (altQuery == null || altBudget <= 0) {
                    if (altQuery != null) partial.set(true)
                    emptyList()
                } else {
                    coroutineScope {
                        listOf(
                            async { bounded(partial, altBudget) { WurmzApi.searchComics(altQuery, typeFilter, failOnError = true) } },
                            async { bounded(partial, altBudget) { KomikIndoApi.searchComics(altQuery, typeFilter, failOnError = true) } },
                            async { bounded(partial, altBudget) { BacaKomikApi.searchComics(altQuery, typeFilter, failOnError = true) } }
                        ).awaitAll().flatten()
                    }
                }
            }
        }

        val sortedResult = rankResults(
            normalizeComics(rawAll), variants, trimmed
        ) ?: return@withContext ComicSearchOutcome(
            emptyList(), !partial.get()
        )
        withContext(Dispatchers.Main) {
            registerComics(sortedResult)
        }
        return@withContext ComicSearchOutcome(
            sortedResult, !partial.get()
        )
    }


    /** Queries that name the adult shelf itself, not a title/tag. */
    internal fun isGenericAdultQuery(query: String): Boolean =
        SearchAliasHelper.normalize(query) in setOf(
            "18", "18 plus", "r18", "r 18", "adult", "hentai",
            "ecchi", "mature", "smut", "dewasa"
        )

    /**
     * A generic adult query
     * ("18+", "hentai") is not a searchable title/tag at either
     * source, so it browses their catalog instead of searching
     * the literal text and returning near-nothing.
     */
    /**
     * Merge ordinary + slow adult provider results, starting
     * the alias fallback as soon as the ordinary set returns
     * empty instead of after every adult request finishes:
     * waiting for a hanging adult source (up to 2.8 s) left
     * no room for alias resolution inside the global-search
     * caller's 3.2 s limit, so an alternate-title match was
     * discarded with the timeout. The fallback runs beside
     * the adult requests and both sets merge.
     */
    internal suspend fun collectWithAliasFallback(
        ordinary: List<Deferred<List<ComicItem>>>,
        adult: List<Deferred<List<ComicItem>>>,
        fallback: suspend () -> List<ComicItem>
    ): List<ComicItem> = coroutineScope {
        val ordinaryResults = ordinary.awaitAll().flatten()
        val fallbackDeferred = if (ordinaryResults.isEmpty()) {
            async { fallback() }
        } else null
        val adultResults = adult.awaitAll().flatten()
        ordinaryResults + adultResults +
            (fallbackDeferred?.await().orEmpty())
    }

    /**
     * Bounded provider call: a timeout is partial, never a
     * genuine empty result, so callers must not cache it as
     * complete. Every provider blocks on synchronous HTTP
     * inside Dispatchers.IO, which coroutine cancellation
     * cannot interrupt: a plain withTimeoutOrNull still
     * waits for the blocking call, so one hanging ordinary
     * provider (or alternate-title search) could hold the
     * merge past the global-search budget and discard the
     * completed results. Run detached and abandon the
     * await at the deadline; the abandoned request ends
     * under its own HTTP call timeout.
     */
    internal suspend fun bounded(
        partial: AtomicBoolean,
        timeoutMs: Long,
        block: suspend () -> List<ComicItem>
    ): List<ComicItem> {
        val result = detachedTimeout(timeoutMs, block)
        if (result == null) partial.set(true)
        return result.orEmpty()
    }

    /** Abandon a blocking call at [timeoutMs]; see [bounded]. */
    internal suspend fun <T> detachedTimeout(
        timeoutMs: Long,
        block: suspend () -> T
    ): T? {
        val deferred = CoroutineScope(Dispatchers.IO).async { block() }
        return try {
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // A throwing provider is a partial result, never a
            // reason to discard siblings that already answered.
            AppLog.swallowed("ComicSearchEngine", e)
            null
        } finally {
            // Timeout/replacement must reach cancellation-aware
            // providers (Kiryuu/Ikiru cancel their HTTP call).
            // Never join: blocking providers ignore cancellation
            // and joining would restore the deadline failure.
            deferred.cancel()
        }
    }

    private suspend fun boundedAdult(
        partial: AtomicBoolean,
        block: suspend () -> List<ComicItem>
    ): List<ComicItem> = bounded(partial, 2800L, block)

    private suspend fun adultSourceResults(
        query: String,
        susuku: Boolean,
        partial: AtomicBoolean
    ): List<ComicItem> {
        val generic = isGenericAdultQuery(query)
        return boundedAdult(partial) {
            if (susuku) {
                if (generic) MangaSusukuApi.fetchCatalog(
                    page = 1, failOnError = true,
                    // Inside the 2.8 s adult bound: reserve
                    // the second half for Sanka instead of
                    // the normal catalog's 3 s direct budget.
                    directBudgetMs =
                        MangaSusukuApi.SEARCH_CATALOG_DIRECT_BUDGET_MS
                )
                else MangaSusukuApi.searchComics(query, failOnError = true)
            } else {
                if (generic) NHentaiApi.fetchCatalog(page = 1, failOnError = true)
                else NHentaiApi.searchComics(query, failOnError = true)
            }
        }
    }

    private suspend fun doujinDesuResults(
        query: String,
        typeFilter: ComicType?,
        partial: AtomicBoolean
    ): List<ComicItem> = boundedAdult(partial) {
        val rows = if (isGenericAdultQuery(query)) {
            DoujinDesuApi.fetchCatalog(typeFilter, page = 1)
        } else {
            DoujinDesuApi.searchComics(query, typeFilter)
        }
        DoujinDesuApi.filterByType(rows, typeFilter)
    }

    /**
     * Genre/tag match: "yuri" or "pregnant" is a tag query, and
     * rows whose stated genres carry it are relevant even when
     * the title never mentions it.
     */
    internal fun genreScore(item: ComicItem, variants: List<String>): Int {
        var best = 0
        for (variant in variants) {
            val q = SearchAliasHelper.normalize(variant)
            if (q.isBlank()) continue
            for (genre in item.genres) {
                val g = SearchAliasHelper.normalize(genre)
                // Token-boundary phrase match only: raw
                // substring gave genre points for "action"
                // inside "reaction", "18" inside "2018", and
                // title abbreviations ("sl", "ri") inside
                // unrelated genres.
                val score = when {
                    g == q -> 640
                    g.isNotBlank() &&
                        (" $g ".contains(" $q ") ||
                            " $q ".contains(" $g ")) -> 560
                    else -> 0
                }
                if (score > best) best = score
            }
        }
        return best
    }

    /**
     * Pure ranking of fetched rows: dedupe by id, score against
     * the alias variants (below 60 drops out), group by canonical
     * title keeping the best source, then cap. Null when nothing
     * scored, so the caller can skip registering an empty result
     * exactly as before. Umineko keeps episode order, cap 12;
     * everything else caps at 30 (5 hid every
     * result past the first screenful of normal titles).
     */
    internal fun rankResults(
        rawAll: List<ComicItem>,
        variants: List<String>,
        trimmed: String
    ): List<ComicItem>? {
        val seenIds = HashSet<String>()
        val dedupedById = rawAll.filter { seenIds.add(it.id) }

        fun sourcePriority(id: String): Int =
            com.literate.novel.data.source.ComicSourceRegistry.priorityFor(id)

        val genericAdult = isGenericAdultQuery(trimmed)
        val scored = dedupedById.mapNotNull { item ->
            var baseScore = maxOf(
                SearchAliasHelper.scoreTitleMatch(item.title, variants),
                genreScore(item, variants)
            )
            // Whole-source adult rows state only genre "18+";
            // the source's own search already matched the query
            // against its tags/title, so a title-only score of 0
            // wrongly dropped every R18 tag hit (pregnant, yuri).
            // Tag query: floor below real title matches. Generic
            // adult query names the adult shelf itself, so adult
            // rows rank first (exact title match still above).
            val adultSource = item.id.startsWith("nh_") ||
                item.id.startsWith("ms_") ||
                item.id.startsWith("dd_")
            if (adultSource) {
                baseScore = maxOf(baseScore, if (genericAdult) 900 else 500)
            }
            if (baseScore < 60) return@mapNotNull null
            // Chapter count is a tiebreak only: at *2 up to 2000
            // it added +4000 and buried exact title matches and
            // every 1-chapter adult row under long manhwa.
            val chapterWeight = item.estimatedChapters.coerceAtMost(50)
            val bonus = sourcePriority(item.id)
            // Bonuses order within a relevance tier only:
            // additive bonuses let a 900-chapter non-exact
            // title outrank the generic-adult shelf and a
            // tag-only hit outrank a real title match.
            item to (baseScore * 1000 + chapterWeight * 2 + bonus)
        }

        if (scored.isEmpty()) return null

        val grouped = LinkedHashMap<String, MutableList<Pair<ComicItem, Int>>>()
        for (pair in scored) {
            val key = SearchAliasHelper.canonicalGroupKey(pair.first.title)
            if (key.isNotBlank()) {
                grouped.getOrPut(key) { ArrayList() }.add(pair)
            }
        }

        val uniqueBest = grouped.values.map { group ->
            val bestScore = group.maxOf { it.second }
            val bestItem = group.maxWith(
                compareBy<Pair<ComicItem, Int>> { it.first.estimatedChapters }
                    .thenBy { sourcePriority(it.first.id) }
                    .thenBy { it.second }
            ).first
            bestItem to bestScore
        }.sortedWith(
            compareByDescending<Pair<ComicItem, Int>> { it.second }
                .thenByDescending { it.first.estimatedChapters }
        ).map { it.first }

        val isUminekoQuery = trimmed.contains("umineko", ignoreCase = true)
        val sortedResult = if (isUminekoQuery) {
            uniqueBest
                .sortedWith(
                    compareBy<ComicItem> {
                        Regex("""episode\s*(\d+)""", RegexOption.IGNORE_CASE)
                            .find(it.title)?.groupValues?.get(1)?.toIntOrNull() ?: 99
                    }.thenBy { it.title }
                )
                .take(12)
        } else {
            uniqueBest.take(30)
        }
        return sortedResult
    }
}
