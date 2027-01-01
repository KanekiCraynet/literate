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
    fun `gate hides per-title adult items while locked only`() {
        val items = listOf(
            item(id = "ky_a", genres = listOf("Action")),
            item(id = "ky_b", genres = listOf("Mature")),
            item(id = "nh_c", genres = listOf("18+"))
        )
        assertEquals(
            listOf("ky_a"),
            gateAdultComics(items, adultUnlocked = false).map { it.id }
        )
        val unlocked = gateAdultComics(items, adultUnlocked = true)
        assertEquals(3, unlocked.size)
        assertTrue(unlocked[1].isAdult)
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
            """{"className":"comic-card","href":"/detail/manhwa/spicy",
               "src":"/covers/c.jpg","className":"comic-title",
               "children":"Spicy"}""",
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
}
