package com.literate.novel.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Regression for the ComicRepository/MainActivity split
 * (23 Dec 2026): the extracted collaborators must keep the exact
 * ranking, title-cleaning, interleave, and enrichment-selection
 * behavior the god objects had inline.
 */
class CollaboratorExtractionTest {

    private fun item(
        id: String,
        title: String,
        estimatedChapters: Int = 0,
        chapters: List<ComicChapter> = emptyList(),
        genres: List<String> = emptyList(),
        isAdult: Boolean = false
    ) = ComicItem(
        id = id,
        title = title,
        type = ComicType.MANGA,
        path = id,
        coverUrl = "",
        status = "Ongoing",
        genres = genres,
        chapters = chapters,
        estimatedChapters = estimatedChapters,
        isAdult = isAdult
    )

    private fun chapter(number: Int) =
        ComicChapter(number = number, title = "Chapter $number", path = "ch$number")

    @Test
    fun `provider failure is partial only for search callers`() {
        // Catalog contract stays empty-list; search opt-in
        // throws so bounded() marks the outcome partial and
        // the empty result is never cached as complete.
        assertEquals(
            emptyList<ComicItem>(),
            providerFailure("Shinigami", failOnError = false)
        )
        assertThrows(IllegalStateException::class.java) {
            providerFailure("Shinigami", failOnError = true)
        }
        val engine = ComicSearchEngine { }
        val partial = AtomicBoolean(false)
        val rows = runBlocking {
            engine.bounded(partial, 1_000L) {
                providerFailure("MangaSusuku", failOnError = true)
            }
        }
        assertTrue(rows.isEmpty())
        assertTrue(partial.get())
        val complete = AtomicBoolean(false)
        runBlocking {
            engine.bounded(complete, 1_000L) { emptyList() }
        }
        assertFalse(complete.get())
    }

    @Test
    fun `mangasusuku direct stall reserves sanka fallback`() {
        val sankaRow = item("ms_sanka", "Sanka Row")
        val started = System.nanoTime()
        val rows = runBlocking {
            MangaSusukuApi.directThenSanka(
                directBudgetMs = 50L,
                failOnError = true,
                direct = {
                    Thread.sleep(2_000L)
                    listOf(item("ms_direct", "Direct Row"))
                },
                sanka = { listOf(sankaRow) }
            )
        }
        val elapsedMs =
            (System.nanoTime() - started) / 1_000_000L
        assertEquals(listOf(sankaRow), rows)
        assertTrue("elapsed ${elapsedMs}ms", elapsedMs < 1_000L)
        // Both stages successful-empty stays complete; a
        // failed stage beside an empty one is partial.
        assertEquals(
            emptyList<ComicItem>(),
            runBlocking {
                MangaSusukuApi.directThenSanka(
                    50L, true, { emptyList() }, { emptyList() }
                )
            }
        )
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                MangaSusukuApi.directThenSanka(
                    50L, true, { null }, { emptyList() }
                )
            }
        }
        assertEquals(
            emptyList<ComicItem>(),
            runBlocking {
                MangaSusukuApi.directThenSanka(
                    50L, false, { null }, { null }
                )
            }
        )
    }

    @Test
    fun `alias fetch failure is partial successful no-alias complete`() {
        // AniList 503, uncached, no curated aliases: variants
        // fall back to the query but the outcome is partial,
        // so an empty search is not cached as complete.
        val failed = SearchAliasHelper.aliasResolutionFrom(
            "obscure title xyz", null, fetchAttempted = true
        )
        assertEquals(listOf("obscure title xyz"), failed.variants)
        assertFalse(failed.complete)
        // Successful fetch stating no media stays complete.
        val noAlias = SearchAliasHelper.aliasResolutionFrom(
            "obscure title xyz",
            "{\"data\":{\"Page\":{\"media\":[]}}}",
            fetchAttempted = true
        )
        assertEquals(listOf("obscure title xyz"), noAlias.variants)
        assertTrue(noAlias.complete)
        // Short query never fetches: complete.
        assertTrue(
            SearchAliasHelper.aliasResolutionFrom(
                "ab", null, fetchAttempted = false
            ).complete
        )
    }

    @Test
    fun `generic adult catalog reserves sanka inside adult bound`() {
        // 2.8 s boundedAdult: direct budget leaves the second
        // half for Sanka; normal catalog keeps its 3 s budget.
        assertEquals(
            1400L, MangaSusukuApi.SEARCH_CATALOG_DIRECT_BUDGET_MS
        )
        assertTrue(
            MangaSusukuApi.SEARCH_CATALOG_DIRECT_BUDGET_MS * 2 <= 2800L
        )
        assertEquals(
            3000L, MangaSusukuApi.CATALOG_DIRECT_BUDGET_MS
        )
        // Reader direct budget leaves half the 18 s deadline.
        assertTrue(
            MangaSusukuApi.READER_DIRECT_BUDGET_MS * 2 <= 18_000L
        )
    }

    @Test
    fun `reader direct stall reserves sanka pages`() {
        val started = System.nanoTime()
        val pages = runBlocking {
            MangaSusukuApi.directPagesThenSanka(
                directBudgetMs = 50L,
                direct = {
                    Thread.sleep(2_000L)
                    listOf("https://example.invalid/direct.jpg")
                },
                sanka = {
                    listOf("https://example.invalid/sanka.jpg")
                }
            )
        }
        val elapsedMs =
            (System.nanoTime() - started) / 1_000_000L
        assertEquals(
            listOf("https://example.invalid/sanka.jpg"), pages
        )
        assertTrue("elapsed ${elapsedMs}ms", elapsedMs < 1_000L)
        // Direct success wins without touching Sanka.
        var sankaRan = false
        val directPages = runBlocking {
            MangaSusukuApi.directPagesThenSanka(
                directBudgetMs = 1_000L,
                direct = {
                    listOf("https://example.invalid/direct.jpg")
                },
                sanka = {
                    sankaRan = true
                    emptyList()
                }
            )
        }
        assertEquals(
            listOf("https://example.invalid/direct.jpg"),
            directPages
        )
        assertFalse(sankaRan)
    }

    @Test
    fun `search ranking dedupes by id and drops low scores`() {
        val engine = ComicSearchEngine { }
        val ranked = engine.rankResults(
            rawAll = listOf(
                item("sg_1", "Solo Leveling", estimatedChapters = 100),
                item("sg_1", "Solo Leveling", estimatedChapters = 100),
                item("ki_2", "Totally Different Title", estimatedChapters = 500)
            ),
            variants = listOf("Solo Leveling"),
            trimmed = "Solo Leveling"
        )
        assertEquals(listOf("sg_1"), ranked?.map { it.id })
    }

    @Test
    fun `search ranking returns null when nothing scores`() {
        val engine = ComicSearchEngine { }
        assertNull(
            engine.rankResults(
                rawAll = listOf(item("ki_2", "Totally Different Title")),
                variants = listOf("Solo Leveling"),
                trimmed = "Solo Leveling"
            )
        )
    }

    @Test
    fun `search ranking keeps best source per canonical title`() {
        val engine = ComicSearchEngine { }
        val ranked = engine.rankResults(
            rawAll = listOf(
                item("sg_1", "Solo Leveling", estimatedChapters = 50),
                item("ki_2", "Solo Leveling", estimatedChapters = 179)
            ),
            variants = listOf("Solo Leveling"),
            trimmed = "Solo Leveling"
        )
        assertEquals(listOf("ki_2"), ranked?.map { it.id })
    }


    @Test
    fun `tag query keeps adult source and genre matches past five`() {
        val engine = ComicSearchEngine { }
        val normal = (1..8).map {
            item("sg_$it", "Pregnant Wife Story $it", estimatedChapters = 500)
        }
        val ranked = engine.rankResults(
            rawAll = normal + listOf(
                item("nh_1", "Untitled Doujin", estimatedChapters = 1,
                    genres = listOf("18+"), isAdult = true),
                item("ki_9", "Some Series", genres = listOf("Yuri", "Romance"))
            ),
            variants = listOf("pregnant"),
            trimmed = "pregnant"
        )
        val ids = ranked!!.map { it.id }
        assertTrue(ids.size > 5)
        assertTrue("nh_1" in ids)
    }

    @Test
    fun `genre query matches stated genre and generic adult query floors adult`() {
        val engine = ComicSearchEngine { }
        val yuri = engine.rankResults(
            rawAll = listOf(
                item("ki_1", "Quiet Days", genres = listOf("Yuri")),
                item("ki_2", "Loud Days", genres = listOf("Action"))
            ),
            variants = listOf("yuri"), trimmed = "yuri"
        )
        assertEquals(listOf("ki_1"), yuri?.map { it.id })
        assertTrue(engine.isGenericAdultQuery("18+"))
        assertTrue(engine.isGenericAdultQuery("hentai"))
        assertFalse(engine.isGenericAdultQuery("pregnant"))
        val adult = engine.rankResults(
            rawAll = listOf(
                item("nh_7", "Some Doujin", estimatedChapters = 1,
                    genres = listOf("18+"), isAdult = true),
                item("sg_7", "The 18 Year Old Spy", estimatedChapters = 900)
            ),
            variants = listOf("18+"), trimmed = "18+"
        )
        assertEquals("nh_7", adult?.first()?.id)
    }

    @Test
    fun `genre score ignores substring and abbreviation hits`() {
        val rust = RustSearch()
        val reaction = item("ki_1", "Quiet", genres = listOf("Reaction"))
        assertEquals(0, rust.genreScore(reaction.genres, listOf("action")))
        val year = item("ki_2", "Quiet", genres = listOf("2018"))
        assertEquals(0, rust.genreScore(year.genres, listOf("18")))
        val slice = item(
            "ki_3", "Quiet", genres = listOf("Slice of Life")
        )
        assertEquals(0, rust.genreScore(slice.genres, listOf("sl")))
        assertEquals(
            560, rust.genreScore(slice.genres, listOf("slice"))
        )
        assertEquals(
            640, rust.genreScore(slice.genres, listOf("slice of life"))
        )
    }

    @Test
    fun `bonuses stay within relevance tier`() {
        val engine = ComicSearchEngine { }
        val pregnant = engine.rankResults(
            rawAll = listOf(
                item("ms_1", "Untitled", estimatedChapters = 50,
                    genres = listOf("18+"), isAdult = true),
                item("bk_1", "The Pregnant Young Wife",
                    estimatedChapters = 1)
            ),
            variants = listOf("pregnant wife"),
            trimmed = "pregnant wife"
        )
        assertEquals("bk_1", pregnant?.first()?.id)
        val exact = engine.rankResults(
            rawAll = listOf(
                item("nh_1", "Some Doujin", estimatedChapters = 1,
                    genres = listOf("18+"), isAdult = true),
                item("sg_1", "18+", estimatedChapters = 1)
            ),
            variants = listOf("18+"), trimmed = "18+"
        )
        assertEquals("sg_1", exact?.first()?.id)
    }

    @Test
    fun `exact title beats long series partial match`() {
        val engine = ComicSearchEngine { }
        val ranked = engine.rankResults(
            rawAll = listOf(
                item("sg_1", "Yuri", estimatedChapters = 3),
                item("sg_2", "Yuri Is No Joke Extra Long Saga", estimatedChapters = 2000)
            ),
            variants = listOf("yuri"), trimmed = "yuri"
        )
        assertEquals("sg_1", ranked?.first()?.id)
    }

    @Test
    fun `cloud merger title cleaning matches repository behavior`() {
        val merger = ComicCloudProgressMerger(
            repoScope = CoroutineScope(Dispatchers.Unconfined),
            chapterResolver = ComicChapterResolver(),
            getComicById = { null },
            ensureComicRegistered = { },
            updateLookup = { _, _ -> }
        )
        assertEquals("Solo Leveling", merger.cleanComicTitle("Baca Komik Solo Leveling Bahasa Indonesia"))
        assertEquals("Solo Leveling", merger.cleanComicTitle("Solo Leveling Sub Indo"))
        assertEquals("Solo Leveling", merger.readableTitleFromId("sg_solo-leveling"))
        assertEquals("", merger.readableTitleFromId("sg_123e4567-e89b-12d3-a456-426614174000"))
        assertTrue(merger.isUuidLike("md_123e4567-e89b-12d3-a456-426614174000"))
        assertFalse(merger.isUuidLike("sg_solo-leveling"))
    }

    @Test
    fun `cloud echo preserves stored chapter path`() {
        val merger = ComicCloudProgressMerger(
            repoScope = CoroutineScope(Dispatchers.Unconfined),
            chapterResolver = ComicChapterResolver(),
            getComicById = { null },
            ensureComicRegistered = { },
            updateLookup = { _, _ -> }
        )
        val prev = GuestStorage.ComicProgressEntry(
            comicId = "dd_x", title = "X", coverUrl = "",
            currentChapter = 11, currentPosition = 2,
            totalChapters = 3, path = "", updatedAt = 100L,
            chapterPath = "dd_ch_11"
        )
        // Cloud echo: position only, no chapter path.
        val echo = prev.copy(
            currentChapter = 0, identityResolved = false,
            chapterPath = ""
        )
        assertEquals(
            "dd_ch_11",
            merger.mergedChapterPath(
                echo, prev, identity = 11, cloudPosition = 2,
                resolved = true, chapters = emptyList()
            )
        )
        // A newer cloud row does not retain the older path: the
        // chapter at the cloud position names it, or no path.
        val newer = echo.copy(updatedAt = 200L)
        assertEquals(
            "dd_ch_other",
            merger.mergedChapterPath(
                newer, prev, identity = 11, cloudPosition = 2,
                resolved = true,
                chapters = listOf(
                    ComicChapter(10, "Chapter 10", "dd_ch_10"),
                    ComicChapter(11, "Chapter 11", "dd_ch_other")
                )
            )
        )
        assertEquals(
            "",
            merger.mergedChapterPath(
                newer, prev, identity = 11, cloudPosition = 2,
                resolved = true, chapters = emptyList()
            )
        )
        // A different resolved chapter takes its own path.
        assertEquals(
            "dd_ch_12",
            merger.mergedChapterPath(
                echo, prev, identity = 12, cloudPosition = 3,
                resolved = true,
                chapters = listOf(
                    ComicChapter(10, "Chapter 10", "dd_ch_10"),
                    ComicChapter(11, "Chapter 11", "dd_ch_11"),
                    ComicChapter(12, "Chapter 12", "dd_ch_12")
                )
            )
        )
    }

    @Test
    fun `catalog fetcher interleaves sources round robin`() {
        val fetcher = ComicCatalogFetcher(
            CoroutineScope(Dispatchers.Unconfined), ComicCatalogRules()
        )
        val merged = fetcher.interleaveSources(
            listOf(
                listOf(item("a1", "A1"), item("a2", "A2")),
                listOf(item("b1", "B1")),
                emptyList()
            )
        )
        assertEquals(listOf("a1", "b1", "a2"), merged.map { it.id })
        assertEquals(emptyList<ComicItem>(), fetcher.interleaveSources(emptyList()))
    }

    @Test
    fun `enrichment picks only larger agreeing candidate`() {
        val enrichment = ComicChapterEnrichment(ComicChapterResolver())
        val loaded = item(
            "wt_1", "Series",
            chapters = listOf(chapter(50), chapter(51), chapter(53))
        )
        val agreeing = item(
            "sg_1", "Series",
            chapters = listOf(chapter(50), chapter(51), chapter(53), chapter(54))
        )
        val disagreeing = item(
            "ki_1", "Series",
            chapters = listOf(chapter(1), chapter(2), chapter(3), chapter(4), chapter(5))
        )
        val smaller = item("wz_1", "Series", chapters = listOf(chapter(50)))
        assertEquals(
            "sg_1",
            enrichment.pickBestCandidate(loaded, listOf(disagreeing, smaller, agreeing))?.id
        )
        assertNull(enrichment.pickBestCandidate(loaded, listOf(disagreeing, smaller)))
    }

    @Test
    fun `catalog rules keep adult generation guard`() {
        val rules = ComicCatalogRules()
        assertTrue(rules.shouldApplyAdultCatalog(3, 3, "k", "k"))
        assertFalse(rules.shouldApplyAdultCatalog(2, 3, "k", "k"))
        assertFalse(rules.shouldApplyAdultCatalog(3, 3, "k", "other"))
        assertEquals(6L * 60 * 60 * 1000, rules.DETAIL_TTL_MS)
    }

    @Test
    fun `alias fallback starts while adult source still hangs`() =
        runBlocking {
            val engine = ComicSearchEngine { }
            val adultGate = CompletableDeferred<List<ComicItem>>()
            val fallbackStarted = CompletableDeferred<Unit>()
            val merged = async {
                engine.collectWithAliasFallback(
                    ordinary = listOf(async { emptyList() }),
                    adult = listOf(adultGate)
                ) {
                    fallbackStarted.complete(Unit)
                    listOf(item("wz_9", "Alternate Title"))
                }
            }
            // Deterministic: fallback must begin before the
            // hanging adult request is released; waiting for
            // it first starved the fallback out of the
            // global-search budget.
            withTimeout(5_000) { fallbackStarted.await() }
            adultGate.complete(listOf(item("nh_9", "Adult Row")))
            assertEquals(
                listOf("nh_9", "wz_9"),
                withTimeout(5_000) { merged.await() }.map { it.id }
            )
        }

    @Test
    fun `bounded abandons hanging synchronous provider at deadline`() =
        runBlocking {
            val engine = ComicSearchEngine { }
            val partial = AtomicBoolean(false)
            // Synchronous blocking call, like every provider's
            // HTTP inside Dispatchers.IO: cancellation cannot
            // interrupt it, so bounded must abandon the await
            // instead of holding the caller past its budget.
            val started = System.nanoTime()
            val result = withTimeout(5_000) {
                engine.bounded(partial, 50L) {
                    Thread.sleep(2_000)
                    listOf(item("wz_9", "Too Late"))
                }
            }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertEquals(emptyList<ComicItem>(), result)
            assertTrue(partial.get())
            // Deadline regression guard: waiting out the sleep
            // would take ~2s even though the result is empty.
            assertTrue("elapsed ${elapsedMs}ms", elapsedMs < 1_000)
        }

    @Test
    fun `bounded cancellation reaches detached provider`() =
        runBlocking {
            val engine = ComicSearchEngine { }
            val partial = AtomicBoolean(false)
            val cancelled = CompletableDeferred<Unit>()
            val result = engine.bounded(partial, 50L) {
                try {
                    delay(10_000)
                    listOf(item("wz_9", "Too Late"))
                } finally {
                    cancelled.complete(Unit)
                }
            }
            assertEquals(emptyList<ComicItem>(), result)
            assertTrue(partial.get())
            withTimeout(5_000) { cancelled.await() }
        }

    @Test
    fun `bounded throwing provider is partial not fatal`() =
        runBlocking {
            val engine = ComicSearchEngine { }
            val partial = AtomicBoolean(false)
            val result = engine.bounded(partial, 1_000L) {
                throw IllegalStateException("provider down")
            }
            assertEquals(emptyList<ComicItem>(), result)
            assertTrue(partial.get())
        }

    @Test
    fun `throwing provider keeps completed siblings`() =
        runBlocking {
            val engine = ComicSearchEngine { }
            val partial = AtomicBoolean(false)
            val merged = engine.collectWithAliasFallback(
                ordinary = listOf(
                    async {
                        engine.bounded(partial, 1_000L) {
                            throw IllegalStateException("down")
                        }
                    },
                    async {
                        engine.bounded(partial, 1_000L) {
                            listOf(item("wz_1", "Survivor"))
                        }
                    }
                ),
                adult = emptyList()
            ) { emptyList() }
            assertEquals(listOf("wz_1"), merged.map { it.id })
            assertTrue(partial.get())
        }

    @Test
    fun `caller cancellation propagates through bounded`() =
        runBlocking {
            val engine = ComicSearchEngine { }
            val partial = AtomicBoolean(false)
            val providerStarted = CompletableDeferred<Unit>()
            val pastBounded = AtomicBoolean(false)
            val job = async {
                val rows = engine.bounded(partial, 10_000L) {
                    providerStarted.complete(Unit)
                    delay(10_000)
                    listOf(item("wz_9", "Too Late"))
                }
                // Reached only if bounded swallows the
                // cancellation and returns normally.
                pastBounded.set(true)
                rows
            }
            // Cancel only once the provider is really running,
            // so the test cannot pass on a never-started job.
            withTimeout(5_000) { providerStarted.await() }
            job.cancel()
            var cancelled = false
            try {
                job.await()
            } catch (e: kotlinx.coroutines.CancellationException) {
                cancelled = true
            }
            assertTrue(cancelled)
            assertFalse(pastBounded.get())
        }

    @Test
    fun `doujin decimal chapters keep order and unique identity`() {
        val chapters = DoujinDesuApi.orderChapters(
            listOf(
                1.5 to ComicChapter(1, "Chapter 1.5", "dd_ch_b"),
                1.0 to ComicChapter(1, "Chapter 1", "dd_ch_a"),
                2.0 to ComicChapter(2, "Chapter 2", "dd_ch_c")
            )
        )
        assertEquals(
            listOf("dd_ch_a", "dd_ch_b", "dd_ch_c"),
            chapters.map { it.path }
        )
        // Integer chapters keep their identity across the decimal
        // insertion; the decimal carries a synthetic identity.
        assertEquals(
            listOf(
                1,
                DoujinDesuApi.SYNTHETIC_IDENTITY_BASE + 150,
                2
            ),
            chapters.map { it.number }
        )
        assertEquals(listOf(1, 2, 3), chapters.map { it.position })
        assertEquals("Chapter 1.5", chapters[1].title)
    }

    @Test
    fun `doujin detail is never enriched from other providers`() =
        runBlocking {
            val loaded = item(
                "dd_1", "Adult Title",
                chapters = listOf(chapter(1))
            )
            val enriched = ComicChapterEnrichment(
                ComicChapterResolver()
            ).enrich(loaded)
            assertEquals(loaded, enriched)
        }

    @Test
    fun `alias fallback skipped when ordinary providers match`() =
        runBlocking {
            val engine = ComicSearchEngine { }
            var fallbackRan = false
            val merged = engine.collectWithAliasFallback(
                ordinary = listOf(
                    async { listOf(item("sg_9", "Matched")) }
                ),
                adult = emptyList()
            ) {
                fallbackRan = true
                emptyList()
            }
            assertFalse(fallbackRan)
            assertEquals(listOf("sg_9"), merged.map { it.id })
        }
}
