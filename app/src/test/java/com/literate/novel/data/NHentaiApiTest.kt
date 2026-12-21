package com.literate.novel.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// org.json is stubbed on the plain JVM, so detail-shape tests run under Robolectric.
@RunWith(RobolectricTestRunner::class)
class NHentaiApiTest {
    @Test
    fun `page urls spread across verified image shards`() {
        val hosts = (0 until 8).map { NHentaiApi.imageUrl("galleries/1/${it + 1}.webp", it) }
        assertEquals("https://i1.nhentai.net/galleries/1/1.webp", hosts[0])
        assertEquals("https://i2.nhentai.net/galleries/1/2.webp", hosts[1])
        assertEquals("https://i4.nhentai.net/galleries/1/4.webp", hosts[3])
        assertEquals("https://i1.nhentai.net/galleries/1/5.webp", hosts[4])
        assertTrue(hosts.none { it.contains("i5.") })
    }

    @Test
    fun `thumb url is stable per gallery and on verified shard`() {
        val a = NHentaiApi.thumbUrl("galleries/1/cover.webp", "707681")
        val b = NHentaiApi.thumbUrl("/galleries/1/cover.webp", "707681")
        assertEquals(a, b)
        assertTrue(NHentaiApi.THUMB_HOSTS.any { a.startsWith("https://$it.nhentai.net/") })
    }

    private fun galleryJson(id: String, pageCount: Int, numPages: Int?): String {
        val pages = JSONArray()
        for (i in 1..pageCount) {
            pages.put(JSONObject().put("path", "galleries/1/$i.webp"))
        }
        val obj = JSONObject().put("id", id.toInt()).put("pages", pages)
        if (numPages != null) obj.put("num_pages", numPages)
        return obj.toString()
    }

    // 21 Dec 2026 review: a partial page list was returned and
    // cached as the complete chapter.
    @Test
    fun `partial gallery detail is not certified complete`() {
        assertTrue(NHentaiApi.isCompleteGalleryDetail(galleryJson("42", 3, 3), "42"))
        // Fewer pages than num_pages: partial, reject.
        assertFalse(NHentaiApi.isCompleteGalleryDetail(galleryJson("42", 2, 3), "42"))
        // More pages than stated is also not the stated gallery shape.
        assertFalse(NHentaiApi.isCompleteGalleryDetail(galleryJson("42", 4, 3), "42"))
        // Wrong gallery, empty pages, error body.
        assertFalse(NHentaiApi.isCompleteGalleryDetail(galleryJson("43", 3, 3), "42"))
        assertFalse(NHentaiApi.isCompleteGalleryDetail(galleryJson("42", 0, 0), "42"))
        assertFalse(NHentaiApi.isCompleteGalleryDetail("""{"error":"not found"}""", "42"))
        // No num_pages stated: whole paths are all that can be checked.
        assertTrue(NHentaiApi.isCompleteGalleryDetail(galleryJson("42", 2, null), "42"))
        val blankPath = JSONObject()
            .put("id", 42)
            .put("num_pages", 2)
            .put(
                "pages", JSONArray()
                    .put(JSONObject().put("path", "galleries/1/1.webp"))
                    .put(JSONObject().put("path", ""))
            ).toString()
        assertFalse(NHentaiApi.isCompleteGalleryDetail(blankPath, "42"))
    }
}
