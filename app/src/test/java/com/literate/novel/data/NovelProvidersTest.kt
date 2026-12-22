package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Parser regression for the six replacement novel providers
 * (22 Dec 2026 swap) plus removed-provider safety: old ids and
 * old hosts must resolve to nothing, never crash or dispatch.
 * Fixtures mirror the live structures verified that day.
 */
@RunWith(RobolectricTestRunner::class)
class NovelProvidersTest {

    @Test
    fun `registry has six providers with distinct prefixes`() {
        assertEquals(6, NovelProviders.all.size)
        assertEquals(
            listOf("ng_", "kk_", "iw_", "rn_", "kt_", "rue_"),
            NovelProviders.all.map { it.prefix }
        )
    }

    @Test
    fun `removed provider ids and hosts resolve to nothing`() {
        for (oldId in listOf(
            "nf_shadow-slave", "sn_123", "cm_akashic", "lp_umineko",
            "zk_mushoku", "reverend", "lotm"
        )) {
            assertNull(oldId, NovelProviders.byId(oldId))
        }
        for (oldUrl in listOf(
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
    fun `novelgratis catalog detail content parse`() {
        val catalog = NovelGratisApi.parseCatalog(
            """
            <a href="/daftar-pustaka/sooho" class="novel-card reveal">
              <div class="novel-cover">
                <img src="https://cdn.example/sooho.jpg">
                <span class="novel-tag end">Tamat</span>
                <span class="novel-count">242</span>
                <h3 class="novel-title">Sooho</h3>
                <span class="novel-genre-badge genre-c0">Action</span>
              </div>
            </a>
            """.trimIndent()
        )
        assertEquals(1, catalog.size)
        assertEquals("ng_sooho", catalog[0].id)
        assertEquals("Completed", catalog[0].status)
        assertEquals(242, catalog[0].chapters)

        val detail = NovelGratisApi.parseDetail(
            "sooho",
            """
            <div class="novel-detail-cover"><img src="https://cdn.example/sooho.jpg"></div>
            <div class="detail-genre-row"><a href="/genre/action">Action</a></div>
            <h1>Sooho</h1>
            <span class="novel-status-text completed">Tamat</span>
            <span>Rilis 2018</span>
            <span><strong>Author:</strong> <a href="/author/x">Gang Chul</a></span>
            <div class="synopsis"><p>Sinopsis panjang.</p></div>
            <a class="chapter-item" href="/sooho/chapter-2" data-chapter-id="2">
              <span class="chapter-item-title">Chapter 2</span></a>
            <a class="chapter-item" href="/sooho/chapter-1" data-chapter-id="1">
              <span class="chapter-item-title">Chapter 1</span></a>
            """.trimIndent()
        )
        assertEquals(listOf(1, 2), detail!!.chaptersList.map { it.number })
        assertEquals("Gang Chul", detail.author)

        val content = NovelGratisApi.parseContent(
            """<article class="reader-fallback"><h1>Chapter 1</h1>
               <p>Paragraf pertama yang cukup panjang untuk lolos.</p>
               <p>Paragraf kedua.</p></article>"""
        )
        assertTrue(content!!.contains("Paragraf pertama"))
    }

    @Test
    fun `kakuyomu apollo works detail and episode parse`() {
        val apollo = """
            {"props":{"pageProps":{"__APOLLO_STATE__":{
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
        assertEquals(mapOf(1 to "Bab 1: Mulai"), titles)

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
}
