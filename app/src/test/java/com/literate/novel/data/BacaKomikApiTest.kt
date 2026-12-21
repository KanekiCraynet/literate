package com.literate.novel.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// Fixtures mirror the live Sanka bacakomik payload shapes verified
// 21 Dec 2026, which differ from the KomikIndo endpoints: list items
// carry "cover", detail is a top-level "detail" object with
// genres[].title and chapters whose "slug" is a malformed URL with an
// empty "title", and chapter "images" is an array of URL strings.
// org.json is stubbed on the plain JVM, so parser tests run under Robolectric.
@RunWith(RobolectricTestRunner::class)
class BacaKomikApiTest {
    private fun baseComic() = ComicItem(
        id = "bk_fortis-sancta",
        title = "Fortis Sancta",
        type = ComicType.MANHWA,
        path = "https://bacakomik.my/komik/fortis-sancta/",
        coverUrl = "",
        status = "Ongoing",
        genres = emptyList()
    )

    @Test
    fun `list json parses cover field`() {
        val json = JSONObject(
            """
            {"success":true,"komikList":[
              {"title":"Fortis Sancta","slug":"fortis-sancta",
               "cover":"https://i2.wp.com/bacakomik.my/cover.jpg",
               "chapter":"Ch.22","date":"11 menit lalu","type":"manhwa"}
            ]}
            """.trimIndent()
        )
        val items = BacaKomikApi.parseList(json, null)
        assertEquals(1, items.size)
        assertEquals("bk_fortis-sancta", items[0].id)
        assertEquals(ComicType.MANHWA, items[0].type)
        assertEquals("https://i2.wp.com/bacakomik.my/cover.jpg", items[0].coverUrl)
        assertEquals("https://bacakomik.my/komik/fortis-sancta/", items[0].path)
    }

    @Test
    fun `detail json parses status genres synopsis cover chapters`() {
        val json = JSONObject(
            """
            {"success":true,"detail":{
              "title":"Fortis Sancta",
              "cover":"https://i2.wp.com/bacakomik.cx/cover.jpg",
              "status":"Berjalan","type":"Manhwa",
              "synopsis":"Joan dicap sebagai penyihir.",
              "genres":[
                {"title":"Action","slug":"action"},
                {"title":"Fantasy","slug":"fantasy"}
              ],
              "chapters":[
                {"title":"","slug":"https:/bacakomik.cx/fortis-sancta-chapter-2/","date":"1 bulan yang lalu"},
                {"title":"","slug":"https:/bacakomik.cx/fortis-sancta-chapter-10/","date":"1 bulan yang lalu"},
                {"title":"","slug":"https:/bacakomik.cx/fortis-sancta-chapter-1/","date":"1 bulan yang lalu"},
                {"title":"","slug":"https:/bacakomik.cx/fortis-sancta-chapter-2/","date":"dup"}
              ]
            }}
            """.trimIndent()
        )
        val detail = BacaKomikApi.parseDetail(json, baseComic())
        assertEquals("Ongoing", detail.status)
        assertEquals(listOf("Action", "Fantasy"), detail.genres)
        assertEquals("Joan dicap sebagai penyihir.", detail.synopsis)
        assertEquals("https://i2.wp.com/bacakomik.cx/cover.jpg", detail.coverUrl)
        assertEquals(3, detail.chapters.size)
        assertEquals(
            listOf("Chapter 1", "Chapter 2", "Chapter 10"),
            detail.chapters.map { it.title }
        )
        assertEquals(
            "https://bacakomik.my/fortis-sancta-chapter-1/",
            detail.chapters[0].path
        )
        assertEquals(listOf(1, 2, 3), detail.chapters.map { it.number })
    }

    @Test
    fun `detail without detail object keeps original comic`() {
        val comic = baseComic()
        assertEquals(comic, BacaKomikApi.parseDetail(JSONObject("""{"success":true}"""), comic))
    }

    @Test
    fun `chapter json parses image url strings in order without duplicates`() {
        val json = JSONObject(
            """
            {"success":true,"title":"Fortis Sancta Chapter 22","images":[
              "https://cdn.example/001.webp",
              "https://cdn.example/002.webp",
              "https://cdn.example/001.webp"
            ],"navigation":{"next":null,"prev":"https:/bacakomik.cx/fortis-sancta-chapter-21/"}}
            """.trimIndent()
        )
        assertEquals(
            listOf("https://cdn.example/001.webp", "https://cdn.example/002.webp"),
            BacaKomikApi.parseChapterPages(json)
        )
        assertTrue(BacaKomikApi.parseChapterPages(JSONObject("""{"success":true}""")).isEmpty())
    }

    @Test
    fun `chapter json parses object image entries`() {
        val json = JSONObject(
            """{"success":true,"images":[{"url":"https://cdn.example/001.webp"}]}"""
        )
        assertEquals(
            listOf("https://cdn.example/001.webp"),
            BacaKomikApi.parseChapterPages(json)
        )
    }

    @Test
    fun `chapter json with an unusable entry fails the whole list`() {
        // A partial list must not be certifiable as a complete
        // offline download.
        val json = JSONObject(
            """
            {"success":true,"images":[
              "https://cdn.example/001.webp",
              "not-a-url"
            ]}
            """.trimIndent()
        )
        assertTrue(BacaKomikApi.parseChapterPages(json).isEmpty())
    }
}
