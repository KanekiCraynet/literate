package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Parser regression for the replacement novel providers
 * (22 Dec 2026 swaps) plus removed-provider safety: old ids and
 * old hosts must resolve to nothing, never crash or dispatch.
 * Fixtures mirror the live structures verified that day.
 */
@RunWith(RobolectricTestRunner::class)
class NovelProvidersTest {

    @Test
    fun `registry has eight providers with distinct prefixes`() {
        assertEquals(8, NovelProviders.all.size)
        assertEquals(
            listOf("kk_", "iw_", "rn_", "kt_", "rue_", "nv_", "lnt_", "lnai_"),
            NovelProviders.all.map { it.prefix }
        )
    }

    @Test
    fun `removed provider ids and hosts resolve to nothing`() {
        for (oldId in listOf(
            "ng_sooho", "nf_shadow-slave", "sn_123", "cm_akashic", "lp_umineko",
            "zk_mushoku", "reverend", "lotm"
        )) {
            assertNull(oldId, NovelProviders.byId(oldId))
        }
        for (oldUrl in listOf(
            "https://novelgratis.com/sooho/chapter-1",
            "https://novelfire.net/book/x/chapter-1",
            "https://sakuranovel.id/x",
            "https://zerokaito.blogspot.com/2024/01/x.html",
            "https://darktranslation.com/x",
            "https://lparchive.org/umineko/x",
            "https://evil.com/?x=kakuyomu.jp"
        )) {
            assertNull(oldUrl, NovelProviders.byHost(oldUrl))
        }
    }

    @Test
    fun `bundled catalog only has live sources`() {
        assertTrue(bundledInitialNovels.isNotEmpty())
        for (novel in bundledInitialNovels) {
            assertTrue(
                novel.id,
                novel.id.startsWith("syo_") || novel.id.startsWith("scribd_")
            )
            assertFalse(novel.coverUrl.contains("novelfire"))
        }
    }

    @Test
    fun `slug encoding round trips labels with spaces`() {
        val id = KaoriTranslationApi.novelId("Mushoku Tensei: Redudancy")
        assertEquals(
            "Mushoku Tensei: Redudancy",
            KaoriTranslationApi.slugOf(id)
        )
    }

    @Test
    fun `kakuyomu apollo works detail and episode parse`() {
        val apollo = """
            {"props":{"pageProps":{"__APOLLO_STATE__":{
              "ROOT_QUERY":{"searchWorks({\"query\":\"\"})":{
                "nodes":[{"__ref":"Work:11054822668302556025"}],
                "pageInfo":{"hasNextPage":false},"totalCount":1}},
              "Work:11054822668302556025":{
                "id":"11054822668302556025","title":"Judul JP",
                "author":{"__ref":"UserAccount:1"},
                "genre":"FANTASY","serialStatus":"RUNNING",
                "publicEpisodeCount":2,"introduction":"Intro",
                "tagLabels":["異世界"],"ogImageUrl":"https://cdn-static.kakuyomu.jp/x.png"
              },
              "UserAccount:1":{"activityName":"Penulis","name":"handle"},
              "Episode:111":{"title":"第一話"},
              "Episode:112":{"title":"第二話"}
            }}}}
        """.trimIndent()
        val html = """<script id="__NEXT_DATA__" type="application/json">""" +
            apollo + "</script>" +
            """<a href="/works/11054822668302556025/episodes/111">1</a>
               <a href="/works/11054822668302556025/episodes/112">2</a>"""
        val works = KakuyomuApi.parseWorks(html)
        assertEquals(1, works.size)
        assertEquals("kk_11054822668302556025", works[0].id)
        assertEquals("Penulis", works[0].author)
        assertTrue(KakuyomuApi.needsTranslation)

        val detail = KakuyomuApi.parseDetail("11054822668302556025", html)
        assertEquals(
            listOf("第一話", "第二話"),
            detail!!.chaptersList.map { it.title }
        )

        val content = KakuyomuApi.parseContent(
            """<div class="widget-episodeBody js-episode-body">
               <p id="p1">本文の段落です。十分な長さがあります。物語はここから始まります。主人公は静かに目を開けました。</p>
               <p class="blank"></p><p id="p2">二つ目。</p></div>"""
        )
        assertTrue(content!!.contains("本文"))
    }

    @Test
    fun `indowebnovel catalog detail content parse`() {
        val catalog = IndoWebNovelApi.parseCatalog(
            """<a href="https://indowebnovel.id/series/shadow-slave/"
                  title="Shadow Slave">
                 <div class="flexbox2-thumb">
                   <img src="https://indowebnovel.id/cover.jpeg">
                 </div></a>"""
        )
        assertEquals("iw_shadow-slave", catalog[0].id)

        val detail = IndoWebNovelApi.parseDetail(
            "shadow-slave",
            """
            <meta property="og:image" content="https://indowebnovel.id/cover.jpeg">
            <div class="series-titlex"><h2>Shadow Slave</h2></div>
            <div class="series-genres"><a href="/genre/action/">Action</a></div>
            <div class="series-synops"><p>Sinopsis.</p></div>
            <li><b>Author</b> <span>Guiltythree</span></li>
            <ul class="series-chapterlists">
              <li><div class="flexch-infoz">
                <a href="https://indowebnovel.id/shadow-slave-chapter-2-x-bahasa-indonesia/">
                  <span>Shadow Slave Chapter 2</span></a></div></li>
              <li><div class="flexch-infoz">
                <a href="https://indowebnovel.id/shadow-slave-chapter-1-y-bahasa-indonesia/">
                  <span>Shadow Slave Chapter 1</span></a></div></li>
            </ul>
            """.trimIndent()
        )
        assertEquals(listOf(1, 2), detail!!.chaptersList.map { it.number })
        assertTrue(
            detail.chaptersList[0].externalUrl!!.contains("chapter-1-y")
        )

        val content = IndoWebNovelApi.parseContent(
            """<h2 class="title-chapter">Chapter 1</h2>
               <div class="tldariinggrissendiribrojangancopy">
                 <div id="content" class="clearfix">
                   <p>Isi chapter yang cukup panjang untuk dibaca.</p>
                 </div>
               </div>
               <div class="pagi-prev"></div>"""
        )
        assertTrue(content!!.contains("Isi chapter"))
    }

    @Test
    fun `ranahnovel catalog detail titles and locked content`() {
        val catalog = RanahNovelApi.parseCatalog(
            """
            <div class="card">
              <img src="/static/covers/shadow.webp">
              <span class="tag status-ongoing">OnGoing</span>
              <h2><a href="/novel/shadow-slave">Shadow Slave</a></h2>
              <p class="meta card-progress">
                <span class="progress">100 / 120 chapter</span>
              </p>
            </div>
            """.trimIndent()
        )
        assertEquals("rn_shadow-slave", catalog[0].id)
        assertEquals(120, catalog[0].chapters)

        val detail = RanahNovelApi.parseDetail(
            "shadow-slave",
            """
            <meta property="og:image" content="https://ranahnovel.com/c.webp">
            <div class="novel-title-block"><h1>Shadow Slave</h1></div>
            <a class="tag" href="/genre/Action">Action</a>
            <a href="/author/Guiltythree">Guiltythree</a>
            <a href="#chapter-list">Daftar Chapter (3)</a>
            <p class="excerpt synopsis-full">Sinopsis penuh.</p>
            """.trimIndent()
        )
        assertEquals(3, detail!!.chaptersList.size)
        assertEquals(
            "https://ranahnovel.com/novel/shadow-slave/chapter-3",
            detail.chaptersList[2].externalUrl
        )

        val titles = RanahNovelApi.parseChapterTitles(
            """{"chapters":[
              {"num":1,"title":"Bab 1: Mulai","published":true,
               "premium_locked":false},
              {"num":2,"title":"Bab 2","published":true,
               "premium_locked":true}
            ]}"""
        )
        assertEquals(mapOf(1 to "Bab 1: Mulai", 2 to "Bab 2"), titles)

        assertNull(
            RanahNovelApi.parseContent(
                """<article class="chapter-content">
                   <p>Chapter ini terkunci untuk member Premium.
                      Login atau tunggu untuk membaca.</p>
                   </article>"""
            )
        )
        val content = RanahNovelApi.parseContent(
            """<article class="chapter-content">
               <p>Sunny duduk di bangku berkarat dengan kopi asli.</p>
               </article>"""
        )
        assertTrue(content!!.contains("Sunny"))
    }

    @Test
    fun `kaori feed groups labels and content parses`() {
        val feed = """
            {"feed":{
              "openSearch${'$'}totalResults":{"${'$'}t":"2"},
              "entry":[
                {"title":{"${'$'}t":"Mushoku Volume 4 Chapter 17"},
                 "category":[{"term":"Mushoku Tensei: Redudancy"}],
                 "link":[{"rel":"alternate",
                   "href":"https://kaoritranslation.blogspot.com/2026/12/x.html"}],
                 "media${'$'}thumbnail":{"url":"https://blogger.example/s72-c/x.png"}},
                {"title":{"${'$'}t":"Mushoku Volume 4 Chapter 16"},
                 "category":[{"term":"Mushoku Tensei: Redudancy"}],
                 "link":[{"rel":"alternate",
                   "href":"https://kaoritranslation.blogspot.com/2026/12/y.html"}]}
              ]
            }}
        """.trimIndent()
        val novels = KaoriTranslationApi.parseFeedNovels(feed)
        assertEquals(1, novels.size)
        assertEquals("Mushoku Tensei: Redudancy", novels[0].title)
        assertTrue(novels[0].coverUrl.contains("/s400/"))

        val content = KaoriTranslationApi.parseContent(
            """<div class="post-body entry-content">
               <p>Isi terjemahan Kaori yang cukup panjang untuk dibaca user.</p>
               </div>"""
        )
        assertTrue(content!!.contains("Kaori"))
    }

    @Test
    fun `ruenovel categories posts locked filter and content`() {
        val categories = RueNovelApi.parseCategories(
            """[
              {"id":159,"name":"Light Novel","slug":"light-novel","count":173},
              {"id":178,"name":"2026","slug":"2026","count":46},
              {"id":195,"name":"Yuusha Party","slug":"yuusha-party","count":118}
            ]"""
        )
        assertEquals(1, categories.size)
        assertEquals(195, categories[0].optInt("id"))

        val posts = RueNovelApi.parsePosts(
            """[{"id":1,"slug":"prolog","featured_media":9,
                 "title":{"rendered":"Yuusha Prolog Volume 1"}}]"""
        )
        assertEquals("prolog", posts[0].slug)
        assertTrue(RueNovelApi.isLockedTitle("[PRO] Chapter 5"))
        assertFalse(RueNovelApi.isLockedTitle("Chapter 5"))

        assertNull(
            RueNovelApi.parseContent(
                """[{"content":{"rendered":
                  "<p>Konten ini terkunci khusus member PRO.</p>"}}]"""
            )
        )
        val content = RueNovelApi.parseContent(
            """[{"content":{"rendered":
              "<p>Isi chapter RueNovel yang cukup panjang untuk dibaca user.</p>"}}]"""
        )
        assertTrue(content!!.contains("RueNovel"))

        val rss = RueNovelApi.parseRss(
            """<rss><channel><item>
              <title>Yuusha Chapter 1</title>
              <link>https://ruenovel.site/yuusha-chapter-1/</link>
              <category><![CDATA[Yuusha Party]]></category>
              <category><![CDATA[Light Novel]]></category>
              </item></channel></rss>"""
        )
        assertEquals(1, rss.size)
        assertEquals(listOf("Yuusha Party"), rss[0].categories)
    }

    @Test
    fun `landing meta parses rue and kaori genre author status`() {
        // RueNovel landing: one comma-packed line.
        val rue = parseLandingMeta(
            "Penulis: Miyama Suzu, genre: Action, Adventure, " +
                "Fantasy, Harem, Romance, Shounen, kategori: " +
                "Light Novel, status: Ongoing, tahun: 2019, " +
                "Synopsis: Yuusha party membuang Orun."
        )
        assertEquals("Miyama Suzu", rue.author)
        assertEquals(
            listOf(
                "Action", "Adventure", "Fantasy", "Harem",
                "Romance", "Shounen"
            ),
            rue.genres
        )
        assertEquals("Ongoing", rue.status)
        assertEquals(2019, rue.year)
        assertTrue(rue.synopsis.contains("Orun"))

        // Kaori landing: Indonesian genre labels normalized.
        val kaori = parseLandingMeta(
            "Genre: Komedi, Romantis, Slice of Life, " +
                "Supernatural, Aksi\nAuthor: Penulis Kaori\n" +
                "Type: Light Novel\n" +
                "Status In COO: Volume 5 (Ongoing)\n" +
                "Year: 2023"
        )
        assertEquals(
            listOf(
                "Comedy", "Romance", "Slice of Life",
                "Supernatural", "Action"
            ),
            kaori.genres
        )
        assertEquals("Penulis Kaori", kaori.author)
        assertEquals("Ongoing", kaori.status)
        assertEquals(2023, kaori.year)

        val tags = RueNovelApi.parseTagNames(
            """[{"id":7,"name":"Fantasy"},
                {"id":8,"name":"Ecchi"}]"""
        )
        assertEquals("Fantasy", tags[7])
        assertTrue(
            hasAdultGenre(normalizeGenres(listOf(tags[8]!!)))
        )
    }

    @Test
    fun `nested div and illustrations survive chapter parsing`() {
        val content = KaoriTranslationApi.parseContent(
            """<div class="post-body entry-content">
               <p>Paragraf pembuka yang cukup panjang untuk lolos.</p>
               <div class="separator"><img src="https://img.example/a.jpg"></div>
               <p>Paragraf sesudah ilustrasi tetap terbaca user.</p>
               </div>"""
        )
        assertTrue(content!!.contains("[[IMG:https://img.example/a.jpg]]"))
        assertTrue(content.contains("sesudah ilustrasi"))
    }

    @Test
    fun `english wp providers parse and reject premium`() {
        val cats = NovelVibesApi.parseCategories(
            """[{"id":600,"name":"Series A","slug":"series-a","count":866},
                {"id":1,"name":"Blog","slug":"blog","count":583}]"""
        )
        assertEquals(1, cats.size)
        val posts = NovelVibesApi.parsePosts(
            """[{"slug":"a-1","title":{"rendered":"A 01"},
                "link":"https://novelvibes.com/a-1/","featured_media":7}]"""
        )
        assertEquals("A 01", posts[0].title)
        assertNull(
            NovelVibesApi.parseRestContent(
                """[{"title":{"rendered":"A 34🔐"},"content":
                    {"rendered":"<p>Premium Content Login to buy access</p>"}}]"""
            )
        )
        val free = NovelVibesApi.parseRestContent(
            """[{"title":{"rendered":"A 01"},"content":
                {"rendered":"<p>English chapter body long enough to read.</p>"}}]"""
        )
        assertTrue(free!!.contains("English chapter"))
        assertTrue(NovelVibesApi.needsTranslation)
        assertTrue(LightNovelsAiApi.needsTranslation)
    }

    @Test
    fun `lightnovelsai html content and premium rejection`() {
        val free = LightNovelsAiApi.parseHtmlContent(
            """<div class="entry-content"><p>Translated English paragraph
               that is long enough for the reader.</p></div>"""
        )
        assertTrue(free!!.contains("Translated English"))
        assertNull(
            LightNovelsAiApi.parseHtmlContent(
                """<div class="entry-content"><p>Preview text here.</p>
                   <p>This is a PREMIUM chapter. Subscribe to our PREMIUM
                   membership plan to read it now.</p></div>"""
            )
        )
    }

    @Test
    fun `lightnovelstranslations catalog detail content parse`() {
        val catalog = LightNovelsTranslationsApi.parseCatalog(
            """<a href="https://lightnovelstranslations.com/novel/faceless-dropout/">
               <img src="https://cdn.example/f.jpg" alt="Faceless Dropout"></a>"""
        )
        assertEquals(1, catalog.size)
        assertEquals("lnt_faceless-dropout", catalog[0].id)
        val detail = LightNovelsTranslationsApi.parseDetail(
            "faceless-dropout",
            """<meta property="og:title" content="Faceless Dropout">
               <meta property="og:image" content="https://cdn.example/f.jpg">
               <a href="https://lightnovelstranslations.com/novel/faceless-dropout/002-next/">Latest release</a>
               <li id="lnt-chapter-1" data-chapter-id="1" class="chapter-item chapter-1 unlock"><span>1:</span><a href="https://lightnovelstranslations.com/novel/faceless-dropout/001-out/" title="1 Out">1 Out</a></li>
               <li id="lnt-chapter-2" data-chapter-id="2" class="chapter-item chapter-2 unlock"><span>2:</span><a href="https://lightnovelstranslations.com/novel/faceless-dropout/002-next/" title="2 Next">2 Next</a></li>
               <li id="lnt-chapter-3" data-chapter-id="3" class="chapter-item chapter-3 lock"><span>3:</span><a href="https://lightnovelstranslations.com/novel/faceless-dropout/003-vip/" title="3 VIP">3 VIP</a></li>"""
        )
        assertEquals(2, detail!!.chaptersList.size)
        assertEquals("1 Out", detail.chaptersList[0].title)
        assertNull(
            LightNovelsTranslationsApi.parseContent(
                """<div class="text_story"><p>Preview paragraph here.</p>
                   <p>Full chapter released in 2 days. Read this chapter
                   early, ahead of public release.</p></div>"""
            )
        )
        val content = LightNovelsTranslationsApi.parseContent(
            """<div class="text_story"><p>English story paragraph that is
               long enough for the reader to enjoy.</p></div>"""
        )
        assertTrue(content!!.contains("English story"))
        assertTrue(LightNovelsTranslationsApi.needsTranslation)
    }

    @Test
    fun `lightnovelstranslations catalog accepts underscore slugs`() {
        val catalog = LightNovelsTranslationsApi.parseCatalog(
            """<a href="https://lightnovelstranslations.com/novel/green_witch/">""" +
                """<img src="https://cdn.example/g.jpg" alt="Green Witch"></a>"""
        )
        assertEquals(1, catalog.size)
        assertEquals("lnt_green_witch", catalog[0].id)
    }

    // --- 23 Dec 2026 audit regressions (live-verified fixtures) ---

    @Test
    fun `kakuyomu chapter with extra attributes and sexual flag`() {
        val content = KakuyomuApi.parseContent(
            """<div class="widget-episodeBody js-episode-body" """ +
                """data-viewer-history-path="/works/1/episodes/2/history">""" +
                """<p>本文の段落です。十分な長さがあります。物語はここから""" +
                """始まります。主人公は静かに目を開けました。</p></div>"""
        )
        assertTrue(content!!.contains("本文"))
        val html = """<script id="__NEXT_DATA__" type="application/json">""" +
            """{"props":{"pageProps":{"__APOLLO_STATE__":{""" +
            """"ROOT_QUERY":{"searchWorks({})":{"nodes":[{"__ref":"Work:123"}],"pageInfo":{"hasNextPage":false}}},""" +
            """"Work:123":{"id":"123","title":"Judul","isSexual":true,""" +
            """"publicEpisodeCount":1}}}}}""" + "</script>"
        assertTrue(KakuyomuApi.parseWorks(html)[0].isAdult)
    }

    @Test
    fun `kaori single quote body and landing entry`() {
        val content = KaoriTranslationApi.parseContent(
            """<div class='post-body entry-content tx-85' data-id='1'>""" +
                """<p>Isi terjemahan Kaori yang cukup panjang untuk dibaca.</p></div>"""
        )
        assertTrue(content!!.contains("Kaori"))
        assertTrue(
            KaoriTranslationApi.isLandingEntry(
                "Mushoku Tensei: Redundancy [LN] Bahasa Indonesia",
                "Mushoku Tensei: Redudancy"
            )
        )
        assertFalse(
            KaoriTranslationApi.isLandingEntry(
                "Mushoku Tensei: Redundancy Jilid 1 Bab 1",
                "Mushoku Tensei: Redudancy"
            )
        )
        assertTrue(
            KaoriTranslationApi.isLandingEntry(
                "Baby Driver [LN] Bahasa Indonesia", "Baby Driver"
            )
        )
        assertFalse(
            KaoriTranslationApi.isLandingEntry(
                "Mushoku Tensei: Redundancy Jilid 1 Ilustrasi",
                "Mushoku Tensei: Redudancy"
            )
        )
    }

    @Test
    fun `indowebnovel typo slugs kept and adult card gated`() {
        val detail = IndoWebNovelApi.parseDetail(
            "shadow-slave",
            """
            <div class="series-titlex"><h2>Shadow Slave</h2></div>
            <ul class="series-chapterlists">
              <li><a href="https://indowebnovel.id/shadow-slave-chapter-277-x/">
                <span>Shadow Slave Chapter 277</span></a></li>
              <li><a href="https://indowebnovel.id/shadow-slave-chatper-276-y/">
                <span>Shadow Slave Chatper 276</span></a></li>
            </ul>
            """.trimIndent()
        )
        assertEquals(2, detail!!.chaptersList.size)
        assertTrue(
            detail.chaptersList[0].externalUrl!!.contains("chatper-276")
        )
        val catalog = IndoWebNovelApi.parseCatalog(
            """<a href="https://indowebnovel.id/series/adult-x/" """ +
                """title="Adult X"><div><img src="https://i.example/c.jpg">""" +
                """<span>adult 18+</span></div></a>"""
        )
        assertTrue(catalog[0].isAdult)
    }

    @Test
    fun `ranahnovel status badge belongs to own card`() {
        // Previous card Completed badge ~2,600 chars before this
        // heading; own badge Ongoing 173 chars before.
        val filler = "x".repeat(2400)
        val catalog = RanahNovelApi.parseCatalog(
            """<span class="tag status-completed">Completed</span>""" +
                filler +
                """<span class="tag status-ongoing">OnGoing</span>""" +
                " ".repeat(140) +
                """<h2><a href="/novel/own-card">Own Card</a></h2>"""
        )
        assertEquals("Ongoing", catalog[0].status)
        val detail = RanahNovelApi.parseDetail(
            "own-card",
            """
            <div class="novel-title-block"><h1>Own Card</h1></div>
            <div>Status Completed Asal Chinese Total 3 chapter</div>
            <a href="/genre/Mature">Mature</a>
            <a href="/genre/Lihat-genre">Lihat genre →</a>
            <a href="#chapter-list">Daftar Chapter (3)</a>
            """.trimIndent()
        )
        assertEquals("Completed", detail!!.status)
        assertTrue(detail.isAdult)
        assertEquals(listOf("Mature"), detail.genres)
        val (titles, locked) = RanahNovelApi.parseChapterRange(
            """{"chapters":[
              {"num":1,"title":"Bab 1","published":true,"premium_locked":false},
              {"num":2,"title":"Bab 2","published":true,"premium_locked":true},
              {"num":3,"title":"Bab 3","published":false,"premium_locked":false}
            ]}"""
        )
        assertEquals(mapOf(1 to "Bab 1", 2 to "Bab 2", 3 to "Bab 3"), titles)
        assertEquals(setOf(2, 3), locked)
    }

    @Test
    fun `ruenovel complete shelf landing and count one excluded`() {
        val categories = RueNovelApi.parseCategories(
            """[
              {"id":180,"name":"Complete","slug":"complete","count":3},
              {"id":212,"name":"Rendatsu","slug":"rendatsu","count":2},
              {"id":213,"name":"Landing Only","slug":"landing-only","count":1}
            ]"""
        )
        assertEquals(1, categories.size)
        assertEquals(212, categories[0].optInt("id"))
        assertTrue(
            RueNovelApi.isLandingTitle(
                "Rendatsu no Kyoushitsu Bahasa Indonesia Light Novel"
            )
        )
        assertFalse(
            RueNovelApi.isLandingTitle(
                "Rendatsu no Kyoushitsu Chapter 1 Volume 1"
            )
        )
    }

    @Test
    fun `novelvibes premium excerpt leaves visible list`() {
        val posts = NovelVibesApi.parsePosts(
            """[
              {"slug":"a-1","title":{"rendered":"TRPM 01"},
               "link":"https://novelvibes.com/a-1/","featured_media":0,
               "excerpt":{"rendered":"<p>Story begins here.</p>"}},
              {"slug":"a-699","title":{"rendered":"TRPM 699"},
               "link":"https://novelvibes.com/a-699/","featured_media":0,
               "excerpt":{"rendered":"<p>Premium Content Login to buy access to this content.</p>"}}
            ]"""
        )
        val visible = NovelVibesApi.visiblePostsWithNumbers(posts)
        assertEquals(1, visible.size)
        assertEquals(1, visible[0].first)
    }

    @Test
    fun `lnt thumbnail anchor does not shadow title anchor`() {
        val catalog = LightNovelsTranslationsApi.parseCatalog(
            """<a href="https://lightnovelstranslations.com/novel/faceless-dropout/">""" +
                """<img src="https://cdn.example/banner-placeholder.jpg" """ +
                """alt="Cover unavailable"></a>""" +
                """<a href="https://lightnovelstranslations.com/novel/faceless-dropout/">""" +
                """Faceless Dropout</a>"""
        )
        assertEquals(1, catalog.size)
        assertEquals("Faceless Dropout", catalog[0].title)
        assertFalse(catalog[0].coverUrl.contains("placeholder"))
    }

    @Test
    fun `age gate and known id rules`() {
        assertTrue(AgeGate.isAdultItem("lnai_82"))
        assertTrue(AgeGate.isAdultItem("nh_1"))
        assertFalse(AgeGate.isAdultItem("nv_600"))
        assertFalse(NovelProviders.isKnownNovelId("ng_my-bini"))
        assertTrue(NovelProviders.isKnownNovelId("lnai_82"))
        assertTrue(NovelProviders.isKnownNovelId("syo_n2710db"))
    }
}
