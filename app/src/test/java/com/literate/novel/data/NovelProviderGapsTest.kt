package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression for the 1 Jan 2027 novel-provider metadata gaps:
 * detail parsers dropped status/author/synopsis/rating/genres
 * the source pages carry, so detail overwrote catalog metadata
 * and cleared adult gates. Fixtures mirror the live structures
 * verified that day.
 */
@RunWith(RobolectricTestRunner::class)
class NovelProviderGapsTest {

    @Test
    fun `lnt detail keeps status tags author synopsis rating adult`() {
        val detail = LightNovelsTranslationsApi.parseDetail(
            "foo",
            """
            <meta property="og:title" content="Foo">
            <meta property="og:image" content="https://lightnovelstranslations.com/wp-content/uploads/cover.webp">
            <meta property="og:description" content="Truncated og text">
            <div class="novel_status">Completed</div>
            <div class="novel_tags_list">
              <div class="novel_tags_item">
                <span>Action</span> <span>Mature</span>
                <span>Different World (Isekai)</span>
                <span>OP Main Lead</span>
              </div>
            </div>
            <div class="novel_detail_info"><ul>
              <li><span>Author:</span> Ryuto</li>
              <li><span>Translator:</span> Kurono</li>
            </ul></div>
            <div class="novel_text">
              <p>First synopsis paragraph.</p>
              <p>Second synopsis paragraph.</p>
              <div class="alternate_titles"><p>Alt</p></div>
            </div>
            <span class="lnt-rating-average">4.50 / 5</span>
            <span class="lnt-rating-count">12 ratings</span>
            <li id="lnt-chapter-1" class="chapter-item unlock"><a href="https://lightnovelstranslations.com/novel/foo/1-a/" title="1 A">1</a></li>
            """.trimIndent()
        )!!
        assertEquals("Completed", detail.status)
        assertEquals("Ryuto", detail.author)
        assertEquals(listOf("Action", "Mature", "Isekai"), detail.genres)
        assertTrue(detail.synopsis.contains("First synopsis"))
        assertTrue(detail.synopsis.contains("Second synopsis"))
        assertFalse(detail.synopsis.contains("Truncated og"))
        assertEquals(4.5, detail.rating, 0.001)
        assertEquals(12, detail.totalVotes)
        assertTrue(detail.isAdult)
    }

    @Test
    fun `wp series meta parses header not sidebar popular`() {
        val meta = NovelVibesApi.parseCategoryMeta(
            """
            <div class="sertothumb"><img src="https://novelvibes.com/wp-content/uploads/cover.png" class="ts-post-image attachment-post-thumbnail"></div>
            <div class="sertoinfo">
              <div class="sertostat"><span class="Ongoing">Ongoing</span></div>
              <h1 class="entry-title">Foo</h1>
              <div class="sertoauth">
                <div class="serl"><span class="sername">Released</span><span class="serval">2023</span></div>
                <div class="serl"><span class="sername">Author</span><span class="serval"><a href="https://novelvibes.com/writer/x/" rel="tag">Author X</a></span></div>
              </div>
              <div class="sersysn"><div class="sersys entry-content" itemprop="description">
                <p>Series synopsis here.</p>
              </div></div>
              <div class="sertogenre"><a href="https://novelvibes.com/genre/action/" rel="tag">Action</a> <a href="https://novelvibes.com/genre/mature/" rel="tag">Mature</a></div>
            </div>
            <div class="imgseries"><img src="https://novelvibes.com/wp-content/uploads/popular.png"></div>
            <a href="https://novelvibes.com/genre/horror/" rel="tag">Horror</a>
            """.trimIndent()
        )
        assertTrue(meta.coverUrl.endsWith("cover.png"))
        assertEquals(listOf("Action", "Mature"), meta.genres)
        assertEquals("Author X", meta.author)
        assertTrue(meta.synopsis.contains("Series synopsis"))
        assertEquals("Ongoing", meta.status)
        assertEquals(2023, meta.year)
        assertTrue(meta.isAdult)
    }

    @Test
    fun `wp status categories newest post wins mature gates`() {
        val slugById = NovelVibesApi.parseStatusCategories(
            """[{"id":11,"slug":"ongoing"},{"id":12,"slug":"completed"},
                {"id":13,"slug":"mature"}]"""
        )
        val posts = NovelVibesApi.parsePosts(
            """[{"id":1,"slug":"a-1","title":{"rendered":"A 1"},
                "link":"https://novelvibes.com/a-1/",
                "featured_media":0,"categories":[600,11]},
               {"id":2,"slug":"a-2","title":{"rendered":"A 2"},
                "link":"https://novelvibes.com/a-2/",
                "featured_media":0,"categories":[600,12,13]}]"""
        )
        val (status, adult) =
            NovelVibesApi.statusFromCategories(posts, slugById)
        assertEquals("Completed", status)
        assertTrue(adult)
        val (none, notAdult) = NovelVibesApi.statusFromCategories(
            posts, emptyMap()
        )
        assertEquals(STATUS_UNKNOWN, none)
        assertFalse(notAdult)
    }

    @Test
    fun `ranahnovel summary text rating six genres unknown status`() {
        val detail = RanahNovelApi.parseDetail(
            "foo",
            """
            <meta property="og:image" content="https://ranahnovel.com/c.webp">
            <meta property="og:description" content="Truncated og">
            <div class="novel-title-block"><h1>Foo</h1></div>
            <a href="/genre/Action">Action</a>
            <a href="/genre/Adventure">Adventure</a>
            <a href="/genre/Fantasy">Fantasy</a>
            <a href="/genre/Romance">Romance</a>
            <a href="/genre/Comedy">Comedy</a>
            <a href="/genre/Drama">Drama</a>
            <a href="/genre/Horror">Horror</a>
            <a href="/author/X">Penulis X</a>
            <span class="rating-text">
              4.5 / 5
              (6 votes)
            </span>
            <div class="summary-text">
              <p>Paragraf sinopsis pertama.</p>
              <p>Paragraf sinopsis kedua.</p>
            </div>
            <a href="#chapter-list">Daftar Chapter (2)</a>
            """.trimIndent()
        )!!
        assertTrue(detail.synopsis.contains("pertama"))
        assertTrue(detail.synopsis.contains("kedua"))
        assertFalse(detail.synopsis.contains("Truncated og"))
        assertEquals(4.5, detail.rating, 0.001)
        assertEquals(6, detail.totalVotes)
        assertEquals(6, detail.genres.size)
        assertEquals(STATUS_UNKNOWN, detail.status)
        assertEquals("Penulis X", detail.author)
    }

    @Test
    fun `kakuyomu japanese tags mapped year and r15 gate`() {
        val html = """
            <script id="__NEXT_DATA__" type="application/json">
            {"props":{"pageProps":{"__APOLLO_STATE__":{
              "ROOT_QUERY":{"searchWorks({})":{"nodes":[{"__ref":"Work:123"}],
                "pageInfo":{"hasNextPage":false}}},
              "Work:123":{"id":"123","title":"Foo",
                "author":{"__ref":"UserAccount:1"},
                "genre":"FANTASY","serialStatus":"RUNNING",
                "publicEpisodeCount":10,
                "publishedAt":"2024-05-01T00:00:00Z",
                "introduction":"Intro.",
                "isSexual":false,"isViolent":false,"isCruel":false,
                "tagLabels":["異世界転生","ハーレム","主人公最強（人脈）",
                             "ざまぁ","R15"]}
            }}}}
            </script>
        """.trimIndent()
        val (novels, _) = KakuyomuApi.parseSearch(html)
        assertEquals(1, novels.size)
        val novel = novels[0]
        assertEquals(2024, novel.releaseYear)
        assertTrue(novel.genres.contains("Fantasy"))
        assertTrue(novel.genres.contains("Isekai"))
        assertTrue(novel.genres.contains("Reincarnation"))
        assertTrue(novel.genres.contains("Harem"))
        assertTrue(novel.genres.contains("Action"))
        assertTrue(novel.genres.contains("Mature"))
        assertFalse(novel.genres.any { it.contains("ざまぁ") })
        assertTrue(novel.isAdult)
    }

    @Test
    fun `indowebnovel full synopsis rating year tags and cache`() {
        val detail = IndoWebNovelApi.parseDetail(
            "foo",
            """
            <meta property="og:image" content="https://indowebnovel.id/cover.jpeg">
            <div class="series-titlex"><h2>Foo</h2></div>
            <div class="series-infoz block"><span class="status Ongoing">Ongoing</span></div>
            <div class="series-infoz score"><span itemprop="ratingValue">4.3</span><meta itemprop="bestRating" content="10"></div>
            <ul class="series-infolist">
              <li><b>Published</b><span>2022</span></li>
              <li><b>Author</b><span>Penulis Y</span></li>
              <li><b>Tags</b><span> <a href="https://indowebnovel.id/tag/system/" rel="tag">System</a>, <a href="https://indowebnovel.id/tag/transmigration/" rel="tag">Transmigration</a>, <a href="https://indowebnovel.id/tag/male-protagonist/" rel="tag">Male Protagonist</a>, <a href="https://indowebnovel.id/tag/smut/" rel="tag">Smut</a></span></li>
            </ul>
            <div class="series-genres"><a href="https://indowebnovel.id/genre/action/" rel="tag">Action</a><a href="https://indowebnovel.id/genre/fantasy/" rel="tag">Fantasy</a></div>
            <div class="series-synops">
              <p><span>Paragraf satu sinopsis.</span></p>
              <p><span>Paragraf dua sinopsis.</span></p>
              <p><span>Paragraf tiga sinopsis.</span></p>
            </div>
            <li><a href="https://indowebnovel.id/foo-chapter-1-x/"><span>Foo Chapter 1</span></a></li>
            """.trimIndent()
        )!!
        assertTrue(detail.synopsis.contains("Paragraf satu"))
        assertTrue(detail.synopsis.contains("Paragraf tiga"))
        assertEquals(4.3, detail.rating, 0.001)
        assertEquals(2022, detail.releaseYear)
        assertTrue(detail.genres.contains("System"))
        assertTrue(detail.genres.contains("Reincarnation"))
        assertFalse(detail.genres.contains("Male Protagonist"))
        assertTrue(detail.isAdult)

        val decoded = IndoWebNovelApi.decodeParsedDetail(
            "foo", IndoWebNovelApi.encodeParsedDetail(detail)
        )!!
        assertEquals(4.3, decoded.rating, 0.001)
        assertEquals(2022, decoded.releaseYear)
    }

    @Test
    fun `syosetsu rating votes isekai flags and other genre codes`() {
        val json = """[{"allcount":3},
          {"ncode":"N1","title":"Isekai","writer":"A","story":"s",
           "general_all_no":10,"end":1,"novel_type":1,"isstop":0,
           "genre":201,"keyword":"魔法","istensei":1,"istenni":0,
           "all_point":900,"all_hyoka_cnt":100,
           "isr15":0,"iszankoku":0},
          {"ncode":"N2","title":"Essay","writer":"B","story":"s",
           "general_all_no":1,"end":0,"novel_type":2,"isstop":0,
           "genre":9903,"keyword":"","istensei":0,"istenni":0,
           "all_point":0,"all_hyoka_cnt":0,
           "isr15":0,"iszankoku":0},
          {"ncode":"N3","title":"Transfer","writer":"C","story":"s",
           "general_all_no":5,"end":1,"novel_type":1,"isstop":0,
           "genre":9999,"keyword":"","istensei":0,"istenni":1,
           "all_point":999,"all_hyoka_cnt":100,
           "isr15":0,"iszankoku":0}]"""
        val novels = SyosetsuApi.parseNovelList(json)
        assertEquals(4.5, novels[0].rating, 0.001)
        assertEquals(100, novels[0].totalVotes)
        assertTrue(novels[0].genres.contains("Fantasy"))
        assertTrue(novels[0].genres.contains("Isekai"))
        assertEquals(listOf("Essay"), novels[1].genres)
        assertEquals(0.0, novels[1].rating, 0.001)
        assertEquals(0, novels[1].totalVotes)
        assertEquals(listOf("Isekai"), novels[2].genres)
        // 9.99 points/evaluator is a 4.995-star average,
        // rounded and capped at 5.
        assertEquals(5.0, novels[2].rating, 0.001)
    }
}
