package com.literate.novel.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Syosetsu cache-poisoning guards: only payloads shaped like the
 * real API response may enter the cache. An error page or a
 * truncated body cached as valid would be served for the whole
 * TTL/stale window.
 */
@RunWith(RobolectricTestRunner::class)
class SyosetsuPayloadGuardTest {

    @Test
    fun `novel list json with an ncode entry is accepted`() {
        val raw = """[{"allcount":1},{"ncode":"n1234ab","title":"x"}]"""
        assertTrue(SyosetsuApi.isNovelListJson(raw))
    }

    @Test
    fun `empty result envelope is accepted`() {
        // The API answers a no-hit search with just the count object.
        assertTrue(SyosetsuApi.isNovelListJson("""[{"allcount":0}]"""))
    }

    @Test
    fun `novel list json without any ncode is rejected`() {
        assertFalse(
            SyosetsuApi.isNovelListJson("""[{"allcount":1},{"title":"x"}]""")
        )
        assertFalse(
            SyosetsuApi.isNovelListJson("""[{"allcount":1},{"ncode":"  "}]""")
        )
    }

    @Test
    fun `garbage and empty bodies are rejected`() {
        assertFalse(SyosetsuApi.isNovelListJson(""))
        assertFalse(SyosetsuApi.isNovelListJson("<html>error</html>"))
        assertFalse(SyosetsuApi.isNovelListJson("[]"))
        assertFalse(SyosetsuApi.isNovelListJson("""{"ncode":"n1234ab"}"""))
    }

    @Test
    fun `chapter list html must reference the novel`() {
        val guard = SyosetsuApi.isChapterListHtml("n1234ab")
        assertTrue(guard("""<a href="/n1234ab/1/">Bab 1</a>"""))
        assertFalse(guard("""<a href="/n9999zz/1/">Bab 1</a>"""))
        assertFalse(guard(""))
    }

    @Test
    fun `chapter list guard rejects bot-check pages`() {
        val guard = SyosetsuApi.isChapterListHtml("n1234ab")
        val challenge = "<html><head><title>Just a moment...</title></head>" +
            "<body>/n1234ab/</body></html>"
        assertFalse(guard(challenge))
    }

    @Test
    fun `chapter content html needs the novel text marker`() {
        assertTrue(
            SyosetsuApi.isChapterContentHtml(
                """<div class="js-novel-text">isi</div>"""
            )
        )
        assertTrue(
            SyosetsuApi.isChapterContentHtml(
                """<div id="novel_honbun">isi</div>"""
            )
        )
        assertFalse(
            SyosetsuApi.isChapterContentHtml("<html><body>404</body></html>")
        )
    }

    @Test
    fun `chapter content guard rejects challenge pages with markers`() {
        val challenge = "<html><head><title>Attention Required</title>" +
            "</head><body>js-novel-text</body></html>"
        assertFalse(SyosetsuApi.isChapterContentHtml(challenge))
    }

    @Test
    fun `bundled Syosetsu titles carry their R15 adult flag`() {
        // API isr15=1/iszankoku=1 for both; without the flag a
        // locked gate showed the title but refused its chapters.
        val syo = bundledInitialNovels.filter { it.id.startsWith("syo_") }
        assertTrue(syo.isNotEmpty())
        assertTrue(syo.all { it.isAdult })
    }
}
