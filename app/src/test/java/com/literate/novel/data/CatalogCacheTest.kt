package com.literate.novel.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.literate.novel.data.db.CatalogCacheDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CatalogCacheTest {
    private fun dao() = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        CatalogCacheDatabase::class.java
    ).allowMainThreadQueries().build().catalogCacheDao()

    private fun item(id: String, title: String) = ComicItem(
        id = id, title = title, type = ComicType.MANHWA, path = "/$id",
        coverUrl = "https://cdn.example/$id.jpg", status = "Ongoing",
        genres = listOf("Manhwa", "Action"), estimatedChapters = 42
    )

    @Test
    fun `store then load preserves order and fields`() = runBlocking {
        val dao = dao()
        CatalogCache.storeTo(dao, "ALL||Semua|Semua", listOf(item("ky_a", "A"), item("ik_b", "B")))
        val loaded = CatalogCache.loadFrom(dao, "ALL||Semua|Semua")
        assertEquals(listOf("ky_a", "ik_b"), loaded.map { it.id })
        assertEquals(listOf("Manhwa", "Action"), loaded[0].genres)
        assertEquals(42, loaded[0].estimatedChapters)
        assertEquals(ComicType.MANHWA, loaded[0].type)
    }

    @Test
    fun `adult rows stored and loaded like any other`() = runBlocking {
        val dao = dao()
        CatalogCache.storeTo(
            dao, "ALL||Semua|Semua",
            listOf(item("ky_a", "A"), item("ms_x", "X"), item("nh_y", "Y"))
        )
        val loaded = CatalogCache.loadFrom(dao, "ALL||Semua|Semua")
        assertEquals(listOf("ky_a", "ms_x", "nh_y"), loaded.map { it.id })
        // Adult metadata flag re-derived from the source prefix.
        assertEquals(listOf(false, true, true), loaded.map { it.isAdult })
    }

    @Test
    fun `replace by key drops stale rows, other keys untouched`() = runBlocking {
        val dao = dao()
        CatalogCache.storeTo(dao, "k1", listOf(item("ky_a", "A"), item("ky_b", "B")))
        CatalogCache.storeTo(dao, "k2", listOf(item("ik_c", "C")))
        CatalogCache.storeTo(dao, "k1", listOf(item("ky_b", "B2")))
        val k1 = CatalogCache.loadFrom(dao, "k1")
        assertEquals(1, k1.size)
        assertEquals("B2", k1[0].title)
        assertEquals(1, CatalogCache.loadFrom(dao, "k2").size)
        assertTrue(CatalogCache.loadFrom(dao, "missing").isEmpty())
    }
}
