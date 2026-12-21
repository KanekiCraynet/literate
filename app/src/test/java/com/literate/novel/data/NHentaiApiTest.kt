package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
