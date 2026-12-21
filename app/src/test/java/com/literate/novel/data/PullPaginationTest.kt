package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PullPaginationTest {

    /** Fake server: rows keyed by immutable id, display order mutable. */
    private class FakeServer(val ids: MutableList<Long>) {
        fun page(afterId: Long?, limit: Int): List<Long> =
            ids.filter { afterId == null || it > afterId }
                .sorted()
                .take(limit)
    }

    @Test
    fun `collects pages until a short page`() {
        val server = FakeServer((1L..5L).toMutableList())
        val cursors = mutableListOf<Long?>()
        val rows = PullPagination.collect(pageSize = 2, maxRows = 10, idOf = { it }) { afterId, limit ->
            cursors += afterId
            server.page(afterId, limit)
        }
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), rows)
        assertEquals(listOf(null, 2L, 4L), cursors)
    }

    @Test
    fun `reorder between pages cannot skip a row`() {
        // Display order changes mid-pull (another device moved a
        // book); keyset paging by id still returns every row once.
        val server = FakeServer((1L..5L).toMutableList())
        var calls = 0
        val rows = PullPagination.collect(pageSize = 2, maxRows = 10, idOf = { it }) { afterId, limit ->
            calls++
            if (calls == 2) server.ids.reverse()
            server.page(afterId, limit)
        }
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), rows)
    }

    @Test
    fun `exact page multiple ends on an empty page`() {
        val server = FakeServer((1L..4L).toMutableList())
        val rows = PullPagination.collect(pageSize = 2, maxRows = 10, idOf = { it }) { afterId, limit ->
            server.page(afterId, limit)
        }
        assertEquals(listOf(1L, 2L, 3L, 4L), rows)
    }

    @Test
    fun `empty first page is an empty result not a failure`() {
        val rows = PullPagination.collect(pageSize = 2, maxRows = 10, idOf = { it: Long -> it }) { _, _ ->
            emptyList()
        }
        assertEquals(emptyList<Long>(), rows)
    }

    @Test
    fun `page failure fails the whole pull`() {
        var calls = 0
        val rows = PullPagination.collect(pageSize = 2, maxRows = 10, idOf = { it: Long -> it }) { afterId, _ ->
            calls++
            if (afterId == null) listOf(1L, 2L) else null
        }
        assertNull(rows)
        assertEquals(2, calls)
    }

    @Test
    fun `row cap fails instead of returning a partial snapshot`() {
        val server = FakeServer((1L..100L).toMutableList())
        val rows = PullPagination.collect(pageSize = 2, maxRows = 3, idOf = { it }) { afterId, limit ->
            server.page(afterId, limit)
        }
        assertNull(rows)
    }

    @Test
    fun `non-advancing cursor fails instead of looping`() {
        val rows = PullPagination.collect(pageSize = 2, maxRows = 100, idOf = { it: Long -> it }) { _, _ ->
            listOf(1L, 2L)
        }
        assertNull(rows)
    }

    @Test
    fun `defaults page at 500 with a 10000 row cap`() {
        assertEquals(500, PullPagination.PAGE_SIZE)
        assertEquals(50_000, PullPagination.MAX_ROWS)
    }

    @Test
    fun `full name cap matches the database constraint`() {
        assertNull(fullNameError("a".repeat(MAX_FULL_NAME_LENGTH)))
        assertNull(fullNameError("  " + "a".repeat(MAX_FULL_NAME_LENGTH) + "  "))
        assertNotNull(fullNameError("a".repeat(MAX_FULL_NAME_LENGTH + 1)))
    }

    @Test
    fun `bio cap matches the database constraint`() {
        assertNull(bioError("a".repeat(MAX_BIO_LENGTH)))
        assertNotNull(bioError("a".repeat(MAX_BIO_LENGTH + 1)))
    }

    @Test
    fun `caps count code points like postgres char_length`() {
        // U+1F600 is one code point but two UTF-16 units.
        val emoji = "\uD83D\uDE00"
        assertNull(bioError(emoji.repeat(MAX_BIO_LENGTH)))
        assertNotNull(bioError(emoji.repeat(MAX_BIO_LENGTH + 1)))
        assertNull(fullNameError(emoji.repeat(MAX_FULL_NAME_LENGTH)))
        assertNotNull(fullNameError(emoji.repeat(MAX_FULL_NAME_LENGTH + 1)))
    }

    @Test
    fun `pull field caps bound legacy oversized rows`() {
        assertEquals("ky_x", PullFieldCaps.itemIdOrNull("ky_x"))
        assertNull(PullFieldCaps.itemIdOrNull(""))
        assertNull(
            PullFieldCaps.itemIdOrNull(
                "x".repeat(PullFieldCaps.MAX_ITEM_ID_LENGTH + 1)
            )
        )
        assertEquals(
            PullFieldCaps.MAX_TITLE_LENGTH,
            PullFieldCaps.title(
                "t".repeat(PullFieldCaps.MAX_TITLE_LENGTH + 500)
            ).length
        )
        assertEquals(
            "https://example.com/c.jpg",
            PullFieldCaps.coverUrl("https://example.com/c.jpg")
        )
        // Emoji at the boundary: 999 chars + one emoji is
        // exactly 1,000 code points and must survive whole;
        // one more char cuts after the emoji, never inside it.
        val emojiTitle = "t".repeat(999) + "\uD83D\uDE00"
        assertEquals(emojiTitle, PullFieldCaps.title(emojiTitle))
        assertEquals(
            emojiTitle,
            PullFieldCaps.title(emojiTitle + "x")
        )
        assertEquals(
            "",
            PullFieldCaps.coverUrl(
                "https://example.com/" +
                    "c".repeat(PullFieldCaps.MAX_COVER_URL_LENGTH)
            )
        )
    }
}
