package com.literate.novel.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ImageRefererTest {

    @Test
    fun `known provider cdns keep their referer`() {
        assertEquals(
            "https://nhentai.net/",
            imageRefererFor("https://i3.nhentai.net/galleries/1/1.jpg")
        )
        assertEquals(
            "https://s1.shinigami.mx/",
            imageRefererFor("https://cdn.shinigami.mx/page/1.jpg")
        )
        assertEquals(
            "https://www.webtoons.com/",
            imageRefererFor("https://webtoon-phinf.pstatic.net/1.jpg")
        )
        assertEquals(
            "https://komikindo.ch/",
            imageRefererFor("https://img.komikindo.lol/1.jpg")
        )
        assertEquals(
            "https://mangapill.com/",
            imageRefererFor("https://cdn.readdetectiveconan.com/1.jpg")
        )
    }

    @Test
    fun `unknown cdn gets same-site referer, query cannot spoof`() {
        assertEquals(
            "https://cdn.komiktap.example/",
            imageRefererFor("https://cdn.komiktap.example/cover.jpg")
        )
        // Provider name in the query string must not select its
        // Referer; matching is by host.
        assertEquals(
            "https://evil.example/",
            imageRefererFor("https://evil.example/x.jpg?from=nhentai.net")
        )
        assertNull(imageRefererFor("not a url"))
    }
}
