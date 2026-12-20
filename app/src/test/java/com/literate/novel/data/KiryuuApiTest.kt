package com.literate.novel.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// org.json is stubbed on the plain JVM, so parser tests run under Robolectric.
@RunWith(RobolectricTestRunner::class)
class KiryuuApiTest {
    private fun mangaJson(): String {
        val term = { taxonomy: String, slug: String, name: String ->
            JSONObject().put("taxonomy", taxonomy).put("slug", slug).put("name", name)
        }
        val item = JSONObject()
            .put("slug", "magic-emperor")
            .put("title", JSONObject().put("rendered", "Magic Emperor"))
            .put(
                "_embedded", JSONObject()
                    .put(
                        "wp:featuredmedia", JSONArray().put(
                            JSONObject().put(
                                "source_url",
                                "https://v8.kiryuu.to/wp-content/uploads/cover.jpg"
                            )
                        )
                    )
                    .put(
                        "wp:term", JSONArray()
                            .put(JSONArray().put(term("status", "ongoing", "Ongoing")))
                            .put(JSONArray().put(term("type", "manhua", "Manhua")))
                            .put(
                                JSONArray()
                                    .put(term("genre", "action", "Action"))
                                    .put(term("genre", "fantasy", "Fantasy"))
                            )
                    )
            )
            .put(
                "content",
                JSONObject().put("rendered", "<p>Zhuo Fan &amp; kaisar sihir.</p>")
            )
        return JSONArray().put(item).toString()
    }

    @Test
    fun `catalog json parses id type cover status genres`() {
        val items = KiryuuApi.parseMangaList(mangaJson(), null)
        assertEquals(1, items.size)
        val item = items[0]
        assertEquals("ky_magic-emperor", item.id)
        assertEquals("Magic Emperor", item.title)
        assertEquals(ComicType.WEBTOON, item.type)
        assertEquals("https://v8.kiryuu.to/wp-content/uploads/cover.jpg", item.coverUrl)
        assertEquals("Ongoing", item.status)
        assertTrue(item.genres.containsAll(listOf("Action", "Fantasy")))
    }

    @Test
    fun `synopsis strips tags and entities`() {
        assertEquals("Zhuo Fan & kaisar sihir.", KiryuuApi.parseSynopsis(mangaJson()))
    }

    @Test
    fun `chapter links dedupe sort and tag post ids`() {
        val html = """
            <a href="https://v8.kiryuu.to/manga/magic-emperor/chapter-2.200/">2</a>
            <a href="https://v8.kiryuu.to/manga/magic-emperor/chapter-1.100/">1</a>
            <a href="https://v8.kiryuu.to/manga/magic-emperor/chapter-2.200/">dup</a>
            <a href="https://v8.kiryuu.to/manga/magic-emperor/chapter-2.5.250/">2.5</a>
            <a href="https://v8.kiryuu.to/manga/other/chapter-9.900/">other</a>
            <a href="https://evil.example/manga/magic-emperor/chapter-3.300/">evil</a>
        """.trimIndent()
        val chapters = KiryuuApi.parseChapterLinks(html, "magic-emperor")
        assertEquals(listOf("ky_ch_100", "ky_ch_200", "ky_ch_250"), chapters.map { it.path })
        assertEquals(
            listOf("Chapter 1", "Chapter 2", "Chapter 2.5"),
            chapters.map { it.title }
        )
    }

    @Test
    fun `chapter images parse in order without duplicates`() {
        val json = JSONObject().put(
            "content", JSONObject().put(
                "rendered",
                """<p><img src="https://cdn.kiryuu.io/img/1.webp" />""" +
                    """<img src="https://cdn.kiryuu.io/img/2.webp" />""" +
                    """<img src='https://cdn.kiryuu.io/img/3.webp' />""" +
                    """<img src="https://cdn.kiryuu.io/img/1.webp" /></p>"""
            )
        ).toString()
        assertEquals(
            listOf(
                "https://cdn.kiryuu.io/img/1.webp",
                "https://cdn.kiryuu.io/img/2.webp",
                "https://cdn.kiryuu.io/img/3.webp"
            ),
            KiryuuApi.parseChapterImages(json)
        )
    }
}
