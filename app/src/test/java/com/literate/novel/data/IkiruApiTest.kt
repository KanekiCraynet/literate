package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IkiruApiTest {
    private val card = """
        <article class="card" data-v-319873eb><a href="/series/1-second" class="cover">
        <img src="https://cdn.ikiru.app/featured/cover.jpg?md5=x&amp;expires=1" alt="Cover 1 Second" loading="lazy">
        <span class="pill"><svg aria-label="Korea Selatan"><title>Korea Selatan</title></svg></span>
        <span class="rating">★ 7.8/10</span></a>
        <h3><a href="/series/1-second">1 Second</a></h3>
        <a href="/series/1-second/chapter/145" class="chapter-link"><strong>Chapter 145</strong></a>
        <a href="/series/1-second/chapter/144" class="chapter-link"><strong>Chapter 144</strong></a>
        </article>
    """.trimIndent()

    @Test
    fun `card parses slug title cover type latest chapter`() {
        val items = IkiruApi.parseCards(card, null)
        assertEquals(1, items.size)
        val item = items[0]
        assertEquals("ik_1-second", item.id)
        assertEquals("1 Second", item.title)
        assertEquals(ComicType.MANHWA, item.type)
        assertTrue(item.coverUrl.startsWith("https://cdn.ikiru.app/featured/cover.jpg"))
        assertEquals(145, item.estimatedChapters)
    }

    @Test
    fun `detail parses status genres synopsis chapters`() {
        val html = """
            <meta property="og:image" content="https://cdn.ikiru.app/featured/cover.jpg">
            <div class="genre-tags"><a href="/advanced-search?genre=Drama" class="pill">Drama</a>
            <a href="/advanced-search?genre=Action" class="pill">Action</a></div>
            <dl><div><dt>Tipe</dt><dd>MANHWA</dd></div>
            <div><dt>Status</dt><dd>ONGOING</dd></div></dl>
            <p class="line-clamp-4 synopsis-text">Pemadam kebakaran legendaris.</p>
            <a href="/series/1-second/chapter/2">2</a>
            <a href="/series/1-second/chapter/1">1</a>
            <a href="/series/1-second/chapter/2">dup</a>
            <a href="/series/other/chapter/9">other</a>
        """.trimIndent()
        val detail = IkiruApi.parseDetail(html, "1-second")
        assertEquals("Ongoing", detail.status)
        assertEquals(listOf("Drama", "Action"), detail.genres)
        assertEquals("Pemadam kebakaran legendaris.", detail.synopsis)
        assertEquals(
            listOf("ik_ch_1-second/1", "ik_ch_1-second/2"),
            detail.chapters.map { it.path }
        )
    }

    @Test
    fun `local cover references are dropped`() {
        val localCard = card.replace(
            "https://cdn.ikiru.app/featured/cover.jpg?md5=x&amp;expires=1",
            "file:///data/user/0/com.literate.novel/files/cover.jpg"
        )
        assertEquals("", IkiruApi.parseCards(localCard, null)[0].coverUrl)
        val detail = IkiruApi.parseDetail(
            """<meta property="og:image" content="asset:///cover.jpg">""",
            "1-second"
        )
        assertEquals("", detail.coverUrl)
    }

    @Test
    fun `chapter images keep order and drop duplicates`() {
        val html = """
            <img src="https://cdn.ikiru.app/1/1-second/chapter-145/001.jpg?v=1">
            <img src="https://cdn.ikiru.app/1/1-second/chapter-145/002.jpg?v=1">
            <img src="https://cdn.ikiru.app/1/1-second/chapter-145/001.jpg?v=1">
            <img src="/logo.png">
        """.trimIndent()
        assertEquals(2, IkiruApi.parseChapterImages(html).size)
    }
}
