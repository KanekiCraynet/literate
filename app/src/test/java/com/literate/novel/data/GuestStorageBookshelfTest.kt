package com.literate.novel.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.literate.novel.data.db.BookshelfEntity
import com.literate.novel.data.db.LiterateDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GuestStorageBookshelfTest {
    private fun dao() = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        LiterateDatabase::class.java
    ).allowMainThreadQueries().build().bookshelfDao()

    @Test
    fun `legacy import inserts novel and comic without overwriting`() = runBlocking {
        val dao = dao()
        dao.upsert(BookshelfEntity("n1", "novel", "READ", 5L))
        GuestStorage.importBookshelvesToRoom(
            dao,
            novels = mapOf("n1" to BookshelfType.WANT_TO_READ, "n2" to BookshelfType.DNF),
            comics = mapOf("c1" to BookshelfType.CURRENTLY_READING)
        )
        val novels = dao.getByType("novel").associate { it.itemId to it.shelf }
        assertEquals(mapOf("n1" to "READ", "n2" to "DNF"), novels)
        assertEquals("CURRENTLY_READING", dao.getByType("comic")[0].shelf)
    }

    @Test
    fun `mirror replaces full state including removals and clear`() = runBlocking {
        val dao = dao()
        GuestStorage.mirrorBookshelvesToRoom(
            dao, "comic",
            mapOf("c1" to BookshelfType.WANT_TO_READ, "c2" to BookshelfType.READ)
        )
        GuestStorage.mirrorBookshelvesToRoom(
            dao, "novel", mapOf("n1" to BookshelfType.READ)
        )
        // c1 removed, c2 shelf changed: full-state replace must reflect both.
        GuestStorage.mirrorBookshelvesToRoom(
            dao, "comic", mapOf("c2" to BookshelfType.CURRENTLY_READING)
        )
        val comics = dao.getByType("comic")
        assertEquals(1, comics.size)
        assertEquals("CURRENTLY_READING", comics[0].shelf)
        // Other type untouched by comic mirror.
        assertEquals(1, dao.getByType("novel").size)
        GuestStorage.mirrorBookshelvesToRoom(dao, "comic", emptyMap())
        assertTrue(dao.getByType("comic").isEmpty())
    }
}
