package com.literate.novel.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.URLEncoder

@RunWith(RobolectricTestRunner::class)
class DoujinDesuApiTest {

    /** Inverse of the bundle XOR chain, for round-trip proof. */
    private fun encrypt(plain: String, nowMs: Long): String {
        val key = DoujinDesuApi.hourlyKey(nowMs / 3600000L)
        val encoded = URLEncoder.encode(plain, "UTF-8")
            .replace("+", "%20")
        val bytes = encoded.toByteArray(Charsets.ISO_8859_1)
        val out = StringBuilder()
        var chain = 42
        for (i in bytes.indices) {
            val cipher = (bytes[i].toInt() and 0xFF) xor
                key[i % key.length].code xor ((i * 13) and 0xFF) xor chain
            out.append("%02x".format(cipher and 0xFF))
            chain = (chain + (cipher and 0xFF)) % 256
        }
        return out.toString()
    }

    @Test
    fun `decrypts hourly xor payload`() {
        val now = 1798818130000L
        val plain = """[{"title":"Contoh Judul é"}]"""
        val decoded = DoujinDesuApi.decryptResponse(
            encrypt(plain, now), now
        )
        assertEquals(plain, decoded)
    }

    @Test
    fun `parses catalog row with genres and chapters`() {
        val row = JSONObject(
            """
            {"slug":"contoh-judul","title":"Contoh Judul",
             "cover_url":"https://pic.desu.xxx/c.webp",
             "status":"publishing","type":"manhwa",
             "chapter_count":12,"author":"Penulis",
             "description":"<div>Sinopsis</div> singkat",
             "manga_genres":[{"genres":{"name":"Yuri"}},
                             {"genres":{"name":"Romance"}}],
             "chapters":[{"id":"ch-2","chapter_number":2},
                         {"id":"ch-1","chapter_number":1}]}
            """.trimIndent()
        )
        val items = DoujinDesuApi.parseList(JSONArray().put(row))
        assertEquals(1, items.size)
        val item = items.first()
        assertEquals("dd_contoh-judul", item.id)
        assertEquals(ComicType.MANHWA, item.type)
        assertEquals("Ongoing", item.status)
        assertTrue(item.isAdult)
        assertTrue("Yuri" in item.genres)
        // List rows carry only the latest chapters upstream, so
        // they must not attach a partial chapter list; detail
        // parsing attaches the full list.
        assertEquals(emptyList<ComicChapter>(), item.chapters)
        assertEquals(12, item.estimatedChapters)
        val detail = DoujinDesuApi.parseItem(row, includeChapters = true)
        assertEquals(listOf(1, 2), detail?.chapters?.map { it.number })
        assertEquals("dd_ch_ch-1", detail?.chapters?.first()?.path)
    }

    @Test
    fun `explicit json nulls are missing not text`() {
        val row = JSONObject(
            """
            {"slug":"contoh","title":"Contoh","cover_url":null,
             "status":null,"type":null,"author":null,
             "artist":"Artis","description":null,
             "manga_genres":[{"genres":{"name":null}},
                             {"genres":{"name":"Yuri"}}],
             "chapters":[{"id":null,"chapter_number":9,"title":null},
                         {"id":"ch-1","chapter_number":1,"title":null}]}
            """.trimIndent()
        )
        val item = DoujinDesuApi.parseList(JSONArray().put(row)).single()
        assertEquals("", item.coverUrl)
        assertEquals("", item.synopsis)
        assertEquals("Artis", item.author)
        assertEquals("Unknown", item.status)
        assertEquals(listOf("18+", "Yuri"), item.genres)
        assertEquals(
            listOf("Chapter 1"),
            DoujinDesuApi.parseItem(row, includeChapters = true)
                ?.chapters?.map { it.title }
        )
    }

    @Test
    fun `failed payload throws instead of reading as empty`() {
        // Transport/parse failure with no cached response: the
        // search engine must mark this partial, never cache it
        // as a complete empty result.
        var threw = false
        try {
            DoujinDesuApi.requireList(null)
        } catch (e: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)
        // A genuine empty payload stays a complete empty result.
        assertEquals(
            emptyList<ComicItem>(),
            DoujinDesuApi.requireList(JSONArray())
        )
    }

    @Test
    fun `type filter drops manhwa from manga rows`() {
        val rows = DoujinDesuApi.parseList(JSONArray()
            .put(JSONObject(
                """{"slug":"a","title":"A","type":"manhwa"}"""
            ))
            .put(JSONObject(
                """{"slug":"b","title":"B","type":"manga"}"""
            )))
        assertEquals(
            listOf("dd_b"),
            DoujinDesuApi.filterByType(rows, ComicType.MANGA)
                .map { it.id }
        )
        assertEquals(2, DoujinDesuApi.filterByType(rows, null).size)
    }
}
