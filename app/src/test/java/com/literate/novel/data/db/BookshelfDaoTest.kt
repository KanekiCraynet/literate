package com.literate.novel.data.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BookshelfDaoTest {
    private fun db() = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        LiterateDatabase::class.java
    ).allowMainThreadQueries().build()

    @Test
    fun `upsert observe delete by type`() = runBlocking {
        val dao = db().bookshelfDao()
        dao.upsert(BookshelfEntity("n1", "novel", "READ", 1L))
        dao.upsert(BookshelfEntity("c1", "comic", "WANT_TO_READ", 2L))
        assertEquals(1, dao.getByType("novel").size)
        assertEquals("READ", dao.observeByType("novel").first()[0].shelf)
        dao.delete("n1", "novel")
        assertTrue(dao.getByType("novel").isEmpty())
        assertEquals(1, dao.getByType("comic").size)
    }

    @Test
    fun `import does not overwrite existing`() = runBlocking {
        val dao = db().bookshelfDao()
        dao.upsert(BookshelfEntity("n1", "novel", "READ", 5L))
        dao.insertIfAbsent(listOf(BookshelfEntity("n1", "novel", "WANT_TO_READ", 1L)))
        assertEquals("READ", dao.getByType("novel")[0].shelf)
    }
}
