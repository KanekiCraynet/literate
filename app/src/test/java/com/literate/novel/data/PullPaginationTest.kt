package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PullPaginationTest {

    @Test
    fun `collects pages until a short page`() {
        val offsets = mutableListOf<Int>()
        val rows = PullPagination.collect(pageSize = 2, maxRows = 10) { offset, limit ->
            offsets += offset
            (offset until minOf(offset + limit, 5)).toList()
        }
        assertEquals(listOf(0, 1, 2, 3, 4), rows)
        assertEquals(listOf(0, 2, 4), offsets)
    }

    @Test
    fun `exact page multiple ends on an empty page`() {
        val rows = PullPagination.collect(pageSize = 2, maxRows = 10) { offset, limit ->
            (offset until minOf(offset + limit, 4)).toList()
        }
        assertEquals(listOf(0, 1, 2, 3), rows)
    }

    @Test
    fun `empty first page is an empty result not a failure`() {
        val rows = PullPagination.collect(pageSize = 2, maxRows = 10) { _, _ ->
            emptyList<Int>()
        }
        assertEquals(emptyList<Int>(), rows)
    }

    @Test
    fun `page failure fails the whole pull`() {
        var calls = 0
        val rows = PullPagination.collect(pageSize = 2, maxRows = 10) { offset, _ ->
            calls++
            if (offset == 0) listOf(1, 2) else null
        }
        assertNull(rows)
        assertEquals(2, calls)
    }

    @Test
    fun `row cap fails instead of returning a partial snapshot`() {
        val rows = PullPagination.collect(pageSize = 2, maxRows = 3) { offset, limit ->
            (offset until offset + limit).toList()
        }
        assertNull(rows)
    }

    @Test
    fun `defaults page at 500 with a 10000 row cap`() {
        assertEquals(500, PullPagination.PAGE_SIZE)
        assertEquals(10_000, PullPagination.MAX_ROWS)
    }
}
