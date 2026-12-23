package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression tests for the 23 Dec 2026 nine-provider audit
 * alignment. Fixtures mirror live structures verified from
 * InstaBox that day (request shape identical to the app).
 */
@RunWith(RobolectricTestRunner::class)
class NovelProvidersAudit20261223Test {

    private fun apolloPage(state: String): String =
        """<script id="__NEXT_DATA__" type="application/json">""" +
            """{"props":{"pageProps":{"__APOLLO_STATE__":$state}}}""" +
            "</script>"

    @Test
    fun `kakuyomu zero result search shows no recommendations`() {
        val html = apolloPage(
            """{
              "ROOT_QUERY":{
                "searchWorks({\"query\":\"zz\"})":{
                  "__typename":"SearchWorkConnection","nodes":[],
                  "pageInfo":{"hasNextPage":false},"totalCount":0},
                "hotWorks({\"first\":20})":{
                  "nodes":[{"__ref":"Work:999"}]}
              },
              "Work:999":{"id":"999","title":"Rekomendasi",
                "genre":"FANTASY","serialStatus":"RUNNING",
                "publicEpisodeCount":10}
            }"""
        )
        val (novels, hasNext) = KakuyomuApi.parseSearch(html)
        assertTrue(novels.isEmpty())
        assertFalse(hasNext)
    }

    @Test
    fun `kakuyomu detail builds full list from apollo toc`() {
        val episodes = (1..5).joinToString(",") { i ->
            """"Episode:10$i":{"title":"第${i}話 題"}"""
        }
        val refs = (1..5).joinToString(",") { i ->
            """{"__ref":"Episode:10$i"}"""
        }
        val html = apolloPage(
            """{
              "Work:42":{"id":"42","title":"Judul","genre":"LOVE_STORY",
                "serialStatus":"RUNNING","publicEpisodeCount":5,
                "isViolent":true,
                "tableOfContentsV2":[{"__ref":"TableOfContentsChapter:"}]},
              "TableOfContentsChapter:":{"id":"",
                "episodeUnions":[$refs]},
              $episodes
            }"""
        ) + """<a href="/works/42/episodes/101">1</a>"""
        val detail = KakuyomuApi.parseDetail("42", html)!!
        assertEquals(5, detail.chaptersList.size)
        assertEquals(
            listOf(1, 2, 3, 4, 5),
            detail.chaptersList.map { it.number }
        )
        assertTrue(detail.chapterListComplete)
        // LOVE_STORY normalized to the Romance filter label.
        assertEquals(listOf("Romance"), detail.genres)
        // Violent signal gates like sexual (one policy).
        assertTrue(detail.isAdult)
    }

    @Test
    fun `syosetsu novel_type isstop genre and adult policy`() {
        val json = """[{"allcount":3},
          {"ncode":"N1","title":"Short","writer":"A","story":"s",
           "general_all_no":1,"end":0,"novel_type":2,"isstop":0,
           "genre":201,"keyword":"異世界転生 R15","isr15":1,
           "iszankoku":0,"isbl":0,"isgl":0},
          {"ncode":"N2","title":"Hiatus","writer":"B","story":"s",
           "general_all_no":50,"end":1,"novel_type":1,"isstop":1,
           "genre":101,"keyword":"恋愛","isr15":0,
           "iszankoku":1,"isbl":1,"isgl":0},
          {"ncode":"N3","title":"BL","writer":"C","story":"s",
           "general_all_no":9,"end":1,"novel_type":1,"isstop":0,
           "genre":102,"keyword":"","isr15":0,
           "iszankoku":0,"isbl":1,"isgl":0}]"""
        val novels = SyosetsuApi.parseNovelList(json)
        assertEquals("Completed", novels[0].status)
        assertEquals("Hiatus", novels[1].status)
        assertEquals("Ongoing", novels[2].status)
        assertTrue(novels[0].genres.contains("Reincarnation"))
        assertTrue(novels[0].genres.contains("Mature"))
        assertTrue(novels[0].isAdult) // R15 stays gated
        assertTrue(novels[1].isAdult) // zankoku gates
        assertFalse(novels[2].isAdult) // BL alone does not gate
    }

    @Test
    fun `ranahnovel wait_state locked and catalog adult genre`() {
        val range = """{"chapters":[
          {"num":89,"title":"Bab 89","published":true,
           "premium_locked":false,"wait_state":"none"},
          {"num":90,"title":"Bab 90","published":true,
           "premium_locked":false,"wait_state":"locked"},
          {"num":91,"title":"Bab 91","published":true,
           "premium_locked":true,"wait_state":"none"}]}"""
        val (titles, locked) = RanahNovelApi.parseChapterRange(range)
        assertEquals(setOf(90, 91), locked)
        assertEquals("Bab 90", titles[90])

        val catalog = RanahNovelApi.parseCatalog(
            """<div class="card novel-card">
               <span class="tag status-ongoing">OnGoing</span>
               <h2><a href="/novel/%EB%84%A4%ED%81%AC">Judul Korea</a></h2>
               <p class="meta"><a href="/author/X">Penulis</a></p>
               <div class="card-genres">
                 <a class="tag tag-sm" href="/genre/Adult">Adult</a>
                 <a class="tag tag-sm" href="/genre/Action">Action</a>
               </div>
               <span class="progress">10 / 20 chapter</span>
               </div>"""
        )
        assertEquals(1, catalog.size)
        assertTrue(catalog[0].id.contains("%25EB"))
        assertTrue(catalog[0].isAdult)
        assertEquals(listOf("Adult", "Action"), catalog[0].genres)
        assertEquals(20, catalog[0].chapters)
    }

    @Test
    fun `indowebnovel detail source numbers adult and status`() {
        val html = """
          <div class="series-titlex"><h2>Shadow Slave</h2></div>
          <div class="series-genres">
            <a href="https://indowebnovel.id/genre/action/">Action</a>
            <a href="https://indowebnovel.id/genre/mature/">Mature</a>
          </div>
          <span class="status ongoing">Ongoing</span>
          <a href="https://indowebnovel.id/shadow-slave-chapter-3068-x-bahasa-indonesia/"><span>Shadow Slave – Chapter 3068 X</span></a>
          <a href="https://indowebnovel.id/shadow-slave-chapter-3067-y-bahasa-indonesia/"><span>Shadow Slave – Chapter 3067 Y</span></a>
          <a href="https://indowebnovel.id/shadow-slave-chapter-1-z-bahasa-indonesia/"><span>Shadow Slave – Chapter 1 Z</span></a>
        """
        val detail = IndoWebNovelApi.parseDetail("shadow-slave", html)!!
        assertEquals(
            listOf(1, 3067, 3068),
            detail.chaptersList.map { it.number }
        )
        assertTrue(detail.isAdult)
        assertEquals("Ongoing", detail.status)
        assertTrue(detail.genres.contains("Action"))
    }

    @Test
    fun `kaori eng series is english and volume numbers encode`() {
        assertTrue(KaoriTranslationApi.isEnglishSeries("[ENG] Foo"))
        assertFalse(KaoriTranslationApi.isEnglishSeries("Foo"))
        val numbered = assignSourceNumbers(
            listOf(
                "Foo Volume 1 Ilustrasi",
                "Foo Volume 1 Prolog",
                "Foo Volume 1 Chapter 1",
                "Foo Volume 1 Chapter 2",
                "Foo Volume 2 Chapter 1"
            )
        )
        assertTrue(numbered.volumeEncoded)
        assertEquals(
            listOf(9999, 10000, 10001, 10002, 20001),
            numbered.numbers
        )
    }

    @Test
    fun `source numbers keep gaps and offset duplicates`() {
        // LightNovelsAI Silver Dragon: source 29..361.
        val lnai = assignSourceNumbers(
            listOf("Series - chapter 29", "Series - chapter 30")
        )
        assertEquals(listOf(29, 30), lnai.numbers)
        assertFalse(lnai.volumeEncoded)
        // NovelVibes duplicate 335 (free + premium copy).
        val nv = assignSourceNumbers(
            listOf("TRPM 335", "TRPM 335🔐", "TRPM 336")
        )
        assertEquals(listOf(335, 100335, 336), nv.numbers)
    }

    @Test
    fun `novelvibes premium excerpt and category meta`() {
        val posts = NovelVibesApi.parsePosts(
            """[{"id":1,"slug":"trpm-479","title":{"rendered":"TRPM 479"},
                "link":"https://novelvibes.com/trpm-479/",
                "featured_media":0,
                "excerpt":{"rendered":"<p>Premium Content Login to buy access</p>"}},
               {"id":2,"slug":"trpm-478","title":{"rendered":"TRPM 478"},
                "link":"https://novelvibes.com/trpm-478/",
                "featured_media":0,
                "excerpt":{"rendered":"<p>Story text</p>"}}]"""
        )
        assertTrue(posts[0].premiumBody)
        assertFalse(posts[1].premiumBody)
        assertNull(
            NovelVibesApi.parseRestContent(
                """[{"title":{"rendered":"TRPM 479"},
                    "content":{"rendered":"<p>Premium Content. Login to buy access to read.</p>"}}]"""
            )
        )
        val meta = NovelVibesApi.parseCategoryMeta(
            """<div class="imgseries"><img src="https://novelvibes.com/wp-content/uploads/2025/cover.png"></div>
               <span><b>Genres</b>:
               <a href="https://novelvibes.com/genre/fantasy/" rel="tag">Fantasy</a>,
               <a href="https://novelvibes.com/genre/mature/" rel="tag">Mature</a></span>"""
        )
        assertTrue(meta.coverUrl.endsWith("cover.png"))
        assertEquals(listOf("Fantasy", "Mature"), meta.genres)
    }

    @Test
    fun `lnt card meta detail locked and site artwork blacklist`() {
        val catalog = LightNovelsTranslationsApi.parseCatalog(
            """<article class="read_list-story-item">
               <div class="item_thumb"><a href="https://lightnovelstranslations.com/novel/foo/">
               <img src="https://lightnovelstranslations.com/wp-content/plugins/lnt-accounts/community/assets/lnt-banner-wordmark.png" alt="Cover unavailable"></a></div>
               <h3><a href="https://lightnovelstranslations.com/novel/foo/">Foo</a></h3>
               <ul class="lnt-b-book-meta"><li>Ongoing</li><li>Translated</li><li>12 Chapters</li></ul>
               <div class="lnt-b-book-genres">
                 <a href="https://lightnovelstranslations.com/browse/?tag_name%5B0%5D=121">Action</a>
                 <a href="https://lightnovelstranslations.com/browse/?tag_name%5B0%5D=146">Different World (Isekai)</a>
               </div>
               <p class="lnt-b-description">Sinopsis.</p>
               </article>"""
        )
        assertEquals(1, catalog.size)
        assertEquals("", catalog[0].coverUrl)
        assertEquals("Ongoing", catalog[0].status)
        assertEquals(12, catalog[0].chapters)
        assertEquals(listOf("Action", "Isekai"), catalog[0].genres)

        val detail = LightNovelsTranslationsApi.parseDetail(
            "foo",
            """<meta property="og:title" content="Foo">
               <meta property="og:image" content="https://lightnovelstranslations.com/wp-content/uploads/2020/12/cropped-favicon-32px.png">
               <li id="lnt-chapter-1" class="chapter-item unlock"><a href="https://lightnovelstranslations.com/novel/foo/1-a/" title="1 A">1</a></li>
               <li id="lnt-chapter-2" class="chapter-item lock"><a href="https://lightnovelstranslations.com/novel/foo/2-b/" title="2 B">2</a></li>"""
        )!!
        assertEquals("", detail.coverUrl)
        assertEquals(listOf(1), detail.chaptersList.map { it.number })
        assertEquals(listOf(2), detail.lockedChapters.map { it.number })
        assertTrue(detail.chapterNote.contains("VIP"))
    }

    @Test
    fun `rue locked pro and landing excluded with volume numbers`() {
        assertTrue(RueNovelApi.isLockedTitle("Foo Chapter 3 [PRO]"))
        assertTrue(
            RueNovelApi.isLandingTitle(
                "Foo Bahasa Indonesia Light Novel"
            )
        )
        val numbered = assignSourceNumbers(
            listOf(
                "Foo Prolog Volume 1",
                "Foo Chapter 1 Volume 1",
                "Foo Chapter 1 Volume 2"
            ),
            listOf("foo-prolog-vol1", "foo-chapter1-vol1", "foo-chapter1-vol2")
        )
        assertEquals(listOf(10000, 10001, 20001), numbered.numbers)
    }

    @Test
    fun `progress migration maps positional to source once`() {
        val detail = Novel(
            id = "lnai_62", title = "Silver Dragon", coverUrl = "",
            rating = 0.0, totalVotes = 0, status = "Unknown",
            chapters = 333, genres = listOf("Fantasy"),
            author = "Unknown", originalLanguage = "English",
            releaseYear = 0, synopsis = "",
            chaptersList = (29..361).map {
                ChapterItem(it, "Chapter $it")
            }
        )
        // Old positional progress 10 = 10th readable = source 38.
        val migrated = ChapterNumberMigration.migrateProgress(
            ReadingProgress(10, 333, "x", updatedAtMs = 1L), detail
        )
        assertNotNull(migrated)
        assertEquals(38, migrated!!.currentChapter)
        assertEquals(361, migrated.totalChapters)
        // Past the end clamps to last readable, never deletes.
        val clamped = ChapterNumberMigration.migrateProgress(
            ReadingProgress(999, 333, "x"), detail
        )
        assertEquals(361, clamped!!.currentChapter)
        assertTrue(ChapterNumberMigration.needsMigration("kk_1"))
        assertFalse(ChapterNumberMigration.needsMigration("syo_n1"))
        assertFalse(ChapterNumberMigration.needsMigration("rn_foo"))
        assertEquals(
            mapOf(1 to 29, 2 to 30),
            ChapterNumberMigration.mappingFor(
                detail.copy(chaptersList = detail.chaptersList.take(2))
            )
        )
        // NovelVibes old slots counted locked chapters too:
        // old slot 3 is the locked chapter, maps back to 2.
        val nvDetail = detail.copy(
            id = "nv_600",
            chaptersList = listOf(
                ChapterItem(1, "TRPM 1"),
                ChapterItem(2, "TRPM 2"),
                ChapterItem(4, "TRPM 4")
            ),
            lockedChapters = listOf(
                ChapterItem(3, "TRPM 3", locked = true)
            )
        )
        assertEquals(
            mapOf(1 to 1, 2 to 2, 3 to 2, 4 to 4),
            ChapterNumberMigration.mappingFor(nvDetail)
        )
    }

    @Test
    fun `chapter list cache ttl is six hours for syo and ranah`() {
        assertEquals(
            LiterateCache.DETAIL_API_TTL_MS,
            LiterateCache.apiTtlMsFor("syo_ch_n123_p1")
        )
        assertEquals(
            LiterateCache.DETAIL_API_TTL_MS,
            LiterateCache.apiTtlMsFor("rn_chapters_foo_1_100")
        )
        assertEquals(
            LiterateCache.API_TTL_MS,
            LiterateCache.apiTtlMsFor("rn_cat_1_0")
        )
    }

    @Test
    fun `adult item prefixes include novel providers`() {
        assertTrue(AgeGate.isAdultItem("lnai_62"))
        // Per-title adult ids persist through rememberAdultItems;
        // prefix-only checks stay whole-gated providers.
        assertFalse(AgeGate.isAdultItem("kk_123"))
    }
}
