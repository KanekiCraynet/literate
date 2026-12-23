package com.literate.novel.data

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Cross-source chapter enrichment for comic detail, extracted
 * from ComicRepository. Adult sources (nh_/ms_) are never
 * enriched from other providers, the parallel candidate
 * searches and their timeouts are unchanged, and a candidate
 * only replaces chapters when it has more of them and the
 * source chapter numbers agree. Owned by ComicRepository.
 */
internal class ComicChapterEnrichment(
    private val resolver: ComicChapterResolver
) {

    suspend fun enrich(baseLoaded: ComicItem): ComicItem {
        var loaded = baseLoaded
    // Chapter enrichment from other sources runs in parallel:
    // serially these three searches+details added up to ~7s of
    // timeout budget to every detail open under 180 chapters.
    if (!loaded.id.startsWith("nh_") && !loaded.id.startsWith("ms_") &&
        (loaded.id.startsWith("wt_") || loaded.chapters.size < 180)
    ) {
        val aliases = SearchAliasHelper.getCuratedAliases(loaded.title).take(2)
        val base = loaded
        val candidates = coroutineScope {
            val sg = async {
                if (base.id.startsWith("sg_")) null else {
                    val matches = aliases.flatMap { q ->
                        withTimeoutOrNull(2200L) {
                            ShinigamiApi.searchComics(q, typeFilter = null, page = 1)
                        }.orEmpty()
                    }
                    val best = resolver.pickChapterSourceMatch(base.title, aliases, matches, base.type)
                    if (best != null &&
                        (best.estimatedChapters > base.chapters.size || base.chapters.size <= 15)
                    ) {
                        withTimeoutOrNull(3000L) { ShinigamiApi.fetchComicDetail(best) }
                            ?.let { it.copy(chapters = resolver.sanitizeChapters(it.chapters)) }
                    } else null
                }
            }
            val md = async {
                if (base.id.startsWith("md_")) null else {
                    val matches = aliases.flatMap { q ->
                        withTimeoutOrNull(2500L) {
                            MangaDexApi.searchComics(q, typeFilter = null, page = 1)
                        }.orEmpty()
                    }
                    val best = resolver.pickChapterSourceMatch(base.title, aliases, matches, base.type)
                    if (best != null) {
                        withTimeoutOrNull(3000L) { MangaDexApi.fetchComicDetail(best) }
                            ?.let { it.copy(chapters = resolver.sanitizeChapters(it.chapters)) }
                    } else null
                }
            }
            val wz = async {
                if (base.id.startsWith("wz_")) null else {
                    val matches = aliases.flatMap { q ->
                        withTimeoutOrNull(2200L) {
                            WurmzApi.searchComics(q, typeFilter = null)
                        }.orEmpty()
                    }
                    val best = resolver.pickChapterSourceMatch(base.title, aliases, matches, base.type)
                    if (best != null &&
                        (best.estimatedChapters > base.chapters.size || base.chapters.size <= 15)
                    ) {
                        withTimeoutOrNull(3000L) { WurmzApi.fetchComicDetail(best) }
                            ?.let { it.copy(chapters = resolver.sanitizeChapters(it.chapters)) }
                    } else null
                }
            }
            val umineko = async {
                if (base.id.startsWith("km_") ||
                    !base.title.contains("Umineko", ignoreCase = true)
                ) null else {
                    val matches = withTimeoutOrNull(2500L) {
                        BacaKomikApi.searchComics("Umineko", base.type)
                    }.orEmpty()
                    val best = resolver.pickChapterSourceMatch(
                        base.title,
                        listOf(base.title, "Umineko no Naku Koro ni"),
                        matches.filter { it.title.contains("Umineko", ignoreCase = true) }
                    )
                    if (best != null) {
                        withTimeoutOrNull(3000L) { KeiyoushiComicApi.fetchComicDetail(best) }
                            ?.let { it.copy(chapters = resolver.sanitizeChapters(it.chapters)) }
                    } else null
                }
            }
            listOfNotNull(sg.await(), md.await(), wz.await(), umineko.await())
        }
        val bestCandidate = pickBestCandidate(loaded, candidates)
        if (bestCandidate != null) {
            loaded = loaded.copy(
                synopsis = loaded.synopsis.ifBlank { bestCandidate.synopsis },
                genres = if (bestCandidate.genres.size > loaded.genres.size) {
                    bestCandidate.genres
                } else loaded.genres,
                chapters = bestCandidate.chapters
            )
        }
    }
        return loaded
    }

    internal fun pickBestCandidate(
        loaded: ComicItem,
        candidates: List<ComicItem>
    ): ComicItem? = candidates
        .filter { it.chapters.size > loaded.chapters.size }
        .filter { resolver.chapterNumbersAgree(loaded.chapters, it.chapters) }
        .maxByOrNull { it.chapters.size }
}
