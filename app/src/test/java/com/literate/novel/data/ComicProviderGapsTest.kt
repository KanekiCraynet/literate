package com.literate.novel.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// Regression tests for the comic provider audit: per-title adult
// gating, fake genre/status echo, type-label-as-genre, ignored
// author fields, and detail overwrite guards.
// org.json is stubbed on the plain JVM, so parser tests run under Robolectric.
@RunWith(RobolectricTestRunner::class)
class ComicProviderGapsTest {

    private fun item(
        id: String = "ky_x",
        status: String = "Unknown",
        genres: List<String> = emptyList(),
        isAdult: Boolean = false
    ) = ComicItem(
        id = id, title = "X", type = ComicType.MANHWA, path = "/x",
        coverUrl = "", status = status, genres = genres, isAdult = isAdult
    )

    @Test
    fun `adult signal matches adult genres only`() {
        for (g in listOf("Ecchi", "Mature", "Hentai", "18+", "Adult", "Smut", " ecchi ")) {
            assertTrue(g, comicAdultSignal(listOf("Action", g)))
        }
        assertFalse(comicAdultSignal(listOf("Action", "Romance", "Seinen")))
        assertFalse(comicAdultSignal(emptyList()))
    }

    @Test
    fun `normalized strips type label genres and derives adult`() {
        val n = item(genres = listOf("Manhwa", "Action", "Ecchi")).normalizedComic()
        assertEquals(listOf("Action", "Ecchi"), n.genres)
        assertTrue(n.isAdult)
    }

    @Test
    fun `normalize keeps per-title adult items and derives flag`() {
        val items = listOf(
            item(id = "ky_a", genres = listOf("Action")),
            item(id = "ky_b", genres = listOf("Mature")),
            item(id = "nh_c", genres = listOf("18+"))
        )
        val normalized = normalizeComics(items)
        assertEquals(listOf("ky_a", "ky_b", "nh_c"), normalized.map { it.id })
        assertFalse(normalized[0].isAdult)
        assertTrue(normalized[1].isAdult)
        assertTrue(normalized[2].isAdult)
    }

    @Test
    fun `filter matches real fields and unknown never matches`() {
        val known = item(status = "Completed", genres = listOf("Action"))
        assertTrue(matchesComicFilter(known, "Action", "Completed"))
        assertTrue(matchesComicFilter(known, "Semua", "Semua"))
        assertFalse(matchesComicFilter(known, "Romance", "Completed"))
        val unknown = item()
        assertFalse(matchesComicFilter(unknown, "Action", "Semua"))
        assertFalse(matchesComicFilter(unknown, "Semua", "Ongoing"))
        assertTrue(matchesComicFilter(item(status = "Tamat"), "Semua", "Completed"))
        assertTrue(matchesComicFilter(item(status = "Berjalan"), "Semua", "Ongoing"))
    }

    @Test
    fun `mangapill search does not guess type genre or status`() {
        val html = """
            <a href="/manga/123/solo-tower" class="relative block">
            <figure><img data-src="https://cdn.example/c.jpg" alt="Solo Tower">
            <div class="mt-3 font-black">Solo Tower</div></a>
        """.trimIndent()
        val items = MangaPillApi.parseSearchHtml(html, ComicType.MANGA)
        assertEquals(1, items.size)
        assertEquals(ComicType.MANGA, items[0].type)
        assertEquals("Unknown", items[0].status)
        assertTrue(items[0].genres.isEmpty())
    }

    @Test
    fun `komikindo and bacakomik lists do not echo genre or status`() {
        val json = JSONObject(
            """{"success":true,"komikList":[
              {"title":"Fortis","slug":"fortis","image":"https://x/c.jpg",
               "cover":"https://x/c.jpg","type":"manhwa"}]}"""
        )
        for (items in listOf(
            KomikIndoApi.parseList(json, null),
            BacaKomikApi.parseList(json, null)
        )) {
            assertEquals(1, items.size)
            assertEquals("Unknown", items[0].status)
            assertTrue(items[0].genres.isEmpty())
            assertFalse(items[0].isAdult)
        }
    }

    @Test
    fun `bacakomik detail guards keep known synopsis and genres`() {
        val comic = item(status = "Ongoing", genres = listOf("Action"))
            .copy(synopsis = "Known synopsis")
        val json = JSONObject(
            """{"success":true,"detail":{"status":"","synopsis":"",
              "genres":[],"chapters":[]}}"""
        )
        val detail = BacaKomikApi.parseDetail(json, comic)
        assertEquals("Known synopsis", detail.synopsis)
        assertEquals(listOf("Action"), detail.genres)
        assertEquals("Ongoing", detail.status)
    }

    @Test
    fun `kiryuu parses series author and adult genre without type label`() {
        fun term(taxonomy: String, slug: String, name: String) =
            JSONObject().put("taxonomy", taxonomy).put("slug", slug).put("name", name)
        val manga = JSONObject()
            .put("slug", "spicy-series")
            .put("title", JSONObject().put("rendered", "Spicy Series"))
            .put(
                "_embedded", JSONObject().put(
                    "wp:term", JSONArray()
                        .put(JSONArray().put(term("type", "manhwa", "Manhwa")))
                        .put(
                            JSONArray()
                                .put(term("genre", "ecchi", "Ecchi"))
                                .put(term("genre", "action", "Action"))
                        )
                        .put(JSONArray().put(term("series-author", "jane", "Jane Doe")))
                )
            )
        val items = KiryuuApi.parseMangaList(JSONArray().put(manga).toString(), null)
        assertEquals(1, items.size)
        assertEquals(listOf("Ecchi", "Action"), items[0].genres)
        assertEquals("Jane Doe", items[0].author)
        assertTrue(items[0].isAdult)
        // No status term stated: unknown, not stamped Ongoing.
        assertEquals("Unknown", items[0].status)
    }

    @Test
    fun `shinigami parses author artist taxonomy and adult genre`() {
        val json = """{"data":[{
          "manga_id":"abc","title":"Spicy","status":2,
          "cover_portrait_url":"https://x/c.jpg","description":"d",
          "latest_chapter_number":10,
          "taxonomy":{
            "Format":[{"name":"Manhwa"}],
            "Genre":[{"name":"Action"},{"name":"Mature"}],
            "Author":[{"name":"Jane Doe"}],
            "Artist":[{"name":"John Roe"}]
          }}]}"""
        val items = ShinigamiApi.parseMangaList(json, null)
        assertEquals(1, items.size)
        assertEquals("Jane Doe, John Roe", items[0].author)
        assertTrue(items[0].isAdult)
        assertEquals("Completed", items[0].status)
    }

    @Test
    fun `shinigami detail merge refreshes status and guards blanks`() {
        val comic = item(status = "Ongoing", genres = listOf("Action"))
            .copy(synopsis = "Known", author = "Jane")
        val blank = ShinigamiApi.mergeDetailMeta(
            comic, """{"data":{"description":"","taxonomy":{}}}"""
        )
        assertEquals("Known", blank.synopsis)
        assertEquals(listOf("Action"), blank.genres)
        assertEquals("Ongoing", blank.status)
        assertEquals("Jane", blank.author)

        val refreshed = ShinigamiApi.mergeDetailMeta(
            comic,
            """{"data":{"description":"New","status":2,"taxonomy":{
              "Genre":[{"name":"Ecchi"}],
              "Author":[{"name":"John"}]}}}"""
        )
        assertEquals("New", refreshed.synopsis)
        assertEquals("Completed", refreshed.status)
        assertEquals(listOf("Ecchi"), refreshed.genres)
        assertTrue(refreshed.isAdult)
        assertEquals("John", refreshed.author)
    }

    @Test
    fun `weebcentral search parses status type author and tags`() {
        val html = """
            <article>
            <a href="https://weebcentral.com/series/ABC123/spicy">
            <img src="https://x/c.jpg"></a>
            <a class="link-hover" href="https://weebcentral.com/series/ABC123/spicy">Spicy</a>
            <div><strong>Status:</strong> Complete</div>
            <div><strong>Type:</strong> Manhwa</div>
            <div><strong>Author(s):</strong> <a href="/authors/jane">Jane Doe</a></div>
            <div><strong>Tag(s):</strong> Action, Ecchi</div>
            </article>
        """.trimIndent()
        val items = WeebCentralApi.parseSearchHtml(html, null)
        assertEquals(1, items.size)
        assertEquals(ComicType.MANHWA, items[0].type)
        assertEquals("Completed", items[0].status)
        assertEquals("Jane Doe", items[0].author)
        assertEquals(listOf("Action", "Ecchi"), items[0].genres)
        assertTrue(items[0].isAdult)
    }

    @Test
    fun `ikiru cards state unknown status and no type genre`() {
        val html = """
            <article class="card">
            <a href="/series/spicy-series">x</a>
            <h3><a href="/series/spicy-series">Spicy Series</a></h3>
            <img src="https://x/c.jpg" alt="Cover Spicy">
            <title>Korea Selatan</title>
            <a href="/series/spicy-series/chapter/3">3</a>
            </article>
        """.trimIndent()
        val items = IkiruApi.parseCards(html, null)
        assertEquals(1, items.size)
        assertEquals(ComicType.MANHWA, items[0].type)
        assertEquals("Unknown", items[0].status)
        assertTrue(items[0].genres.isEmpty())
    }

    @Test
    fun `komiku list keeps real genre only and unknown status`() {
        val html = """
            <div class="bge">
            <a href="https://komiku.org/manga/spicy/">
            <img src="https://x/c.jpg"></a>
            <div class="tpe1_inf"><b>Manhwa</b>Ecchi</div>
            <h3>Spicy</h3><p>Desc</p><span>Chapter 5</span>
            </div>
        """.trimIndent()
        val items = KeiyoushiComicApi.parseKomikuList(html, null)
        assertEquals(1, items.size)
        assertEquals(listOf("Ecchi"), items[0].genres)
        assertEquals("Unknown", items[0].status)
        assertTrue(items[0].isAdult)
    }

    @Test
    fun `wurmz and webtoons cards do not stamp fake status or type genre`() {
        val wurmz = WurmzApi.parseWurmzCards(
            """{"className":"comic-card","href":"/detail/manhwa/spicy","src":"/covers/c.jpg","className":"comic-title","children":"Spicy"}""",
            null
        )
        assertEquals(1, wurmz.size)
        assertEquals("Unknown", wurmz[0].status)
        assertTrue(wurmz[0].genres.isEmpty())

        val webtoons = WebtoonsIdApi.parseWebtoonsCards(
            """<a href="https://www.webtoons.com/id/romance/spicy/list?title_no=123">
               <img src="https://x/c.jpg">
               <strong class="title">Spicy</strong>
               <div class="genre">Romantis</div></a>"""
        )
        assertEquals(1, webtoons.size)
        assertEquals("Unknown", webtoons[0].status)
        assertEquals(listOf("Romantis"), webtoons[0].genres)
    }

    @Test
    fun `whole source adult lists carry isAdult`() {
        val nh = NHentaiApi.parseList(
            JSONArray(
                """[{"id":"42","english_title":"Gallery",
                   "thumbnail":"https://x/t.jpg"}]"""
            )
        )
        assertEquals(1, nh.size)
        assertTrue(nh[0].isAdult)

        val ms = MangaSusukuApi.parseList(
            JSONArray(
                """[{"title":"Spicy Series","image":"https://x/c.jpg",
                   "chapter":"Chapter 3"}]"""
            )
        )
        assertEquals(1, ms.size)
        assertTrue(ms[0].isAdult)
        assertEquals("Unknown", ms[0].status)
    }

    @Test
    fun `mangasusuku direct list keeps real slug status chapter`() {
        val html = """
            <div class="bs"><div class="bsx"> <a href="https://mangasusuku.com/komik/set-it/" title="Set It!">
            <div class="limit"><img src="https://x/set.webp"/></div>
            <div class="bigor"><div class="tt">Set It!</div>
            <div class="adds"><div class="epxs">Chapter 128</div></div></div></a></div></div>
            <div class="bs"><div class="bsx"> <a href="https://mangasusuku.com/komik/done-one/" title="Done One">
            <div class="limit"><span class="status Completed">Completed</span>
            <img src="https://x/done.jpg"/></div>
            <div class="adds"><div class="epxs">Chapter 46 End</div></div></a></div></div>
        """.trimIndent()
        val rows = MangaSusukuApi.parseDirectList(html)
        assertEquals(2, rows.size)
        assertEquals("ms_set-it", rows[0].id)
        assertEquals(128, rows[0].estimatedChapters)
        assertEquals("Unknown", rows[0].status)
        assertEquals("Completed", rows[1].status)
        assertTrue(rows.all { it.isAdult })
        // Stable title ID, real slug only in path.
        val affair = MangaSusukuApi.parseDirectList(
            """<div class="bsx"> <a href="https://mangasusuku.com/komik/affair-agency/" title="Agensi Perselingkuhan"><div class="epxs">Chapter 9</div></a></div>"""
        )
        assertEquals("ms_agensi-perselingkuhan", affair[0].id)
        assertEquals(
            "https://mangasusuku.com/komik/affair-agency/",
            affair[0].path
        )
        // Non-Latin titles derive a blank slug; the site slug
        // keeps their IDs unique instead of colliding on ms_.
        val nonLatin = MangaSusukuApi.parseDirectList(
            """<div class="bsx"> <a href="https://mangasusuku.com/komik/nihon-one/" title="日本"><div class="epxs">Chapter 1</div></a></div>
               <div class="bsx"> <a href="https://mangasusuku.com/komik/hanguk-two/" title="한국"><div class="epxs">Chapter 2</div></a></div>"""
        )
        assertEquals(
            listOf("ms_nihon-one", "ms_hanguk-two"),
            nonLatin.map { it.id }
        )
        // Numeric entities decode as code points, including
        // supplementary planes; invalid values drop safely.
        assertEquals(
            "A \uD83D\uDE00 \u00A9",
            MangaSusukuApi.decodeHtml(
                "A &#128512; &#169; &#999999999; &#55296;"
            )
        )
    }

    @Test
    fun `mangasusuku direct detail parses metadata and chapters`() {
        val comic = ComicItem(
            id = "ms_set-it", title = "Set It!", type = ComicType.MANGA,
            path = "https://mangasusuku.com/komik/set-it/",
            coverUrl = "", status = "Unknown",
            genres = listOf("18+"), isAdult = true
        )
        val html = """
            <meta property="og:image" content="https://x/set.webp"/>
            <h1 class="entry-title" itemprop="name">Set It!</h1>
            <div class="entry-content entry-content-single" itemprop="description"><p>Sinopsis &amp; cerita.</p></div>
            <table class="infotable"><tbody>
            <tr><td>Status</td><td>Ongoing</td></tr>
            <tr><td>Type</td><td>Manhwa</td></tr>
            <tr><td>Author</td><td>Kim Mundo</td></tr>
            <tr><td>Artist</td><td>Kim Zeta</td></tr>
            </tbody></table>
            <div class="seriestugenre">
            <a href="https://mangasusuku.com/genres/adult/" rel="tag">Adult</a>
            <a href="https://mangasusuku.com/genres/drama/" rel="tag">Drama</a></div>
            <div id="chapterlist"><ul class="clstyle">
            <li data-num="128"><div class="chbox"><div class="eph-num">
            <a href="https://mangasusuku.com/set-it-chapter-128/">
            <span class="chapternum">Chapter 128</span>
            <span class="chapterdate">January 1, 2027</span></a></div></div></li>
            <li data-num="127"><div class="chbox"><div class="eph-num">
            <a href="https://mangasusuku.com/set-it-chapter-127/">
            <span class="chapternum">Chapter 127</span></a></div></div></li>
            </ul></div>
        """.trimIndent()
        val detail = MangaSusukuApi.parseDirectDetail(html, comic)
        assertEquals(ComicType.MANHWA, detail?.type)
        assertEquals("Ongoing", detail?.status)
        assertEquals("Kim Mundo", detail?.author)
        assertEquals(listOf("18+", "Adult", "Drama"), detail?.genres)
        assertEquals("Sinopsis & cerita.", detail?.synopsis)
        assertEquals(128, detail?.estimatedChapters)
        assertEquals(
            listOf("ms_ch_set-it-chapter-127", "ms_ch_set-it-chapter-128"),
            detail?.chapters?.map { it.path }
        )
        // Short list keeps Sanka positional identities (1, 2),
        // not labels (127, 128), so saved resume still resolves
        // to the same path; estimate still uses the label.
        assertEquals(listOf(1, 2), detail?.chapters?.map { it.number })
        // Wrong-work detail is rejected, caller falls back to Sanka.
        assertEquals(
            null,
            MangaSusukuApi.parseDirectDetail(
                html.replace("Set It!", "Other Series"), comic
            )
        )
    }

    @Test
    fun `mangasusuku suffixed and decimal chapters stay distinct`() {
        val comic = ComicItem(
            id = "ms_secret-class", title = "Secret Class",
            type = ComicType.MANGA,
            path = "https://mangasusuku.com/komik/secret-class/",
            coverUrl = "", status = "Unknown",
            genres = listOf("18+"), isAdult = true,
            chapters = listOf(
                ComicChapter(1, "Chapter 1", "ms_ch_old-1")
            )
        )
        fun detail(rows: String) = MangaSusukuApi.parseDirectDetail(
            """<h1 class="entry-title">Secret Class</h1>
               <div id="chapterlist"><ul>$rows</ul></div>""",
            comic
        )
        val suffixed = detail(
            """
            <li data-num="325 End"><a href="https://mangasusuku.com/secret-class-chapter-325/">
            <span class="chapternum">Chapter 325 End</span></a></li>
            <li data-num="37 b"><a href="https://mangasusuku.com/secret-class-chapter-37-b/">
            <span class="chapternum">Chapter 37 b</span></a></li>
            <li data-num="37 a"><a href="https://mangasusuku.com/secret-class-chapter-37-a/">
            <span class="chapternum">Chapter 37 a</span></a></li>
            """.trimIndent()
        )
        assertEquals(
            listOf(
                "ms_ch_secret-class-chapter-37-a",
                "ms_ch_secret-class-chapter-37-b",
                "ms_ch_secret-class-chapter-325"
            ),
            suffixed?.chapters?.map { it.path }
        )
        // Display order is a, b, 325; identities stay legacy
        // Sanka (b=1, a=2, 325=3) so saved resume identity 2
        // still opens 37 a. No silent migration.
        assertEquals(listOf(2, 1, 3), suffixed?.chapters?.map { it.number })
        assertEquals(
            "ms_ch_secret-class-chapter-37-a",
            suffixed?.chapters?.firstOrNull { it.number == 2 }?.path
        )
        // Sanka route: identical order and identities.
        val sanka = MangaSusukuApi.parseSankaChapters(
            org.json.JSONArray(
                """[{"slug":"secret-class-chapter-325","title":"Chapter 325 End"},
                    {"slug":"secret-class-chapter-37-b","title":"Chapter 37 b"},
                    {"slug":"secret-class-chapter-37-a","title":"Chapter 37 a"}]"""
            )
        )
        assertEquals(suffixed?.chapters, sanka)
        // Sanitize must not renumber legacy identities to
        // display position.
        val sanitized = ComicRepository.sanitizeChapters(
            suffixed!!.chapters
        )
        assertEquals(listOf(2, 1, 3), sanitized.map { it.number })
        assertEquals(listOf(1, 2, 3), sanitized.map { it.position })
        // Volume-prefixed labels: display by chapter number,
        // saved identity is the historical sanitized rank
        // (1 = Vol 2 Chapter 1), on both routes.
        val volume = MangaSusukuApi.parseSankaChapters(
            org.json.JSONArray(
                """[{"slug":"vol2-ch1","title":"Vol 2 Chapter 1"},
                    {"slug":"vol2-ch15","title":"Vol 2 Chapter 1.5"},
                    {"slug":"vol1-ch2","title":"Vol 1 Chapter 2"}]"""
            )
        )
        assertEquals(
            listOf(
                "Vol 2 Chapter 1", "Vol 2 Chapter 1.5",
                "Vol 1 Chapter 2"
            ),
            volume.map { it.title }
        )
        assertEquals(listOf(1, 2, 3), volume.map { it.number })
        assertEquals(
            listOf(1, 2, 3),
            ComicRepository.sanitizeChapters(volume)
                .map { it.number }
        )
        val decimal = detail(
            """
            <li data-num="1.5"><a href="https://mangasusuku.com/secret-class-chapter-1-5/">
            <span class="chapternum">Chapter 1.5</span></a></li>
            <li data-num="1"><a href="https://mangasusuku.com/secret-class-chapter-1/">
            <span class="chapternum">Chapter 1</span></a></li>
            """.trimIndent()
        )
        assertEquals(listOf(1, 2), decimal?.chapters?.map { it.number })
        // Two chapters labeled 2 and 3 keep Sanka identities
        // 1 and 2: resume identity 2 stays chapter 3's path.
        val short = detail(
            """
            <li data-num="3"><a href="https://mangasusuku.com/secret-class-chapter-3/">
            <span class="chapternum">Chapter 3</span></a></li>
            <li data-num="2"><a href="https://mangasusuku.com/secret-class-chapter-2/">
            <span class="chapternum">Chapter 2</span></a></li>
            """.trimIndent()
        )
        assertEquals(listOf(1, 2), short?.chapters?.map { it.number })
        assertEquals(
            "ms_ch_secret-class-chapter-3",
            short?.chapters?.firstOrNull { it.number == 2 }?.path
        )
        // Suffix breaks equal-value ties only: 37 b (37) sorts
        // before 37.01, not after it via a folded 37.02 key.
        val suffixVsDecimal = detail(
            """
            <li data-num="37.01"><a href="https://mangasusuku.com/secret-class-chapter-37-01/">
            <span class="chapternum">Chapter 37.01</span></a></li>
            <li data-num="37 b"><a href="https://mangasusuku.com/secret-class-chapter-37-b/">
            <span class="chapternum">Chapter 37 b</span></a></li>
            """.trimIndent()
        )
        assertEquals(
            listOf(
                "ms_ch_secret-class-chapter-37-b",
                "ms_ch_secret-class-chapter-37-01"
            ),
            suffixVsDecimal?.chapters?.map { it.path }
        )
        // No parseable chapters: empty, not retained old list,
        // so caller attempts Sanka fallback.
        assertEquals(
            emptyList<ComicChapter>(),
            detail("")?.chapters
        )
    }

    @Test
    fun `mangasusuku direct chapter pages parse reader payload`() {
        val html = """ts_reader.run({"sources":[{"images":["https:\/\/cdn.example\/00.jpg","https:\/\/cdn.example\/01.jpg"]}]})"""
        assertEquals(
            listOf(
                "https://cdn.example/00.jpg",
                "https://cdn.example/01.jpg"
            ),
            MangaSusukuApi.parseDirectChapterPages(html)
        )
        assertEquals(
            emptyList<String>(),
            MangaSusukuApi.parseDirectChapterPages("<html></html>")
        )
    }
}
