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
        val loaded = CatalogCache.loadFrom(dao, "ALL||Semua|Semua", adult = false)
        assertEquals(listOf("ky_a", "ik_b"), loaded.map { it.id })
        assertEquals(listOf("Manhwa", "Action"), loaded[0].genres)
        assertEquals(42, loaded[0].estimatedChapters)
        assertEquals(ComicType.MANHWA, loaded[0].type)
    }

    @Test
    fun `adult rows filtered on read when locked`() = runBlocking {
        val dao = dao()
        CatalogCache.storeTo(
            dao, "ALL||Semua|Semua",
            listOf(item("ky_a", "A"), item("ms_x", "X"), item("nh_y", "Y"))
        )
        assertEquals(
            listOf("ky_a"),
            CatalogCache.loadFrom(dao, "ALL||Semua|Semua", adult = false).map { it.id }
        )
        assertEquals(3, CatalogCache.loadFrom(dao, "ALL||Semua|Semua", adult = true).size)
    }

    @Test
    fun `purge adult deletes nh and ms rows, keeps the rest`() = runBlocking {
        val dao = dao()
        CatalogCache.storeTo(
            dao, "k1",
            listOf(item("ky_a", "A"), item("ms_x", "X"), item("nh_y", "Y"))
        )
        CatalogCache.storeTo(dao, "k2", listOf(item("nh_z", "Z"), item("ik_b", "B")))
        CatalogCache.purgeAdultFrom(dao)
        assertEquals(
            listOf("ky_a"),
            CatalogCache.loadFrom(dao, "k1", adult = true).map { it.id }
        )
        assertEquals(
            listOf("ik_b"),
            CatalogCache.loadFrom(dao, "k2", adult = true).map { it.id }
        )
    }

    @Test
    fun `store while locked drops adult rows from in-flight fetch`() = runBlocking {
        val dao = dao()
        CatalogCache.storeTo(
            dao, "k1",
            listOf(item("ky_a", "A"), item("ms_x", "X"), item("nh_y", "Y")),
            adultAllowed = false
        )
        assertEquals(
            listOf("ky_a"),
            CatalogCache.loadFrom(dao, "k1", adult = true).map { it.id }
        )
    }

    @Test
    fun `replace by key drops stale rows, other keys untouched`() = runBlocking {
        val dao = dao()
        CatalogCache.storeTo(dao, "k1", listOf(item("ky_a", "A"), item("ky_b", "B")))
        CatalogCache.storeTo(dao, "k2", listOf(item("ik_c", "C")))
        CatalogCache.storeTo(dao, "k1", listOf(item("ky_b", "B2")))
        val k1 = CatalogCache.loadFrom(dao, "k1", adult = true)
        assertEquals(1, k1.size)
        assertEquals("B2", k1[0].title)
        assertEquals(1, CatalogCache.loadFrom(dao, "k2", adult = true).size)
        assertTrue(CatalogCache.loadFrom(dao, "missing", adult = true).isEmpty())
    }
}
