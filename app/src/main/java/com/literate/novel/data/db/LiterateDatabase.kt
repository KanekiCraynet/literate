package com.literate.novel.data.db

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Local source of truth, built domain by domain. Reading progress is
 * first: it is the user's most valuable data and changes most often.
 * The legacy JSON blob in SharedPreferences is imported once, then
 * Room owns the data.
 */
@Entity(tableName = "reading_progress")
data class ReadingProgressEntity(
    @PrimaryKey val itemId: String,
    val itemType: String,
    val currentChapter: Int,
    val totalChapters: Int,
    val lastReadText: String,
    val updatedAtMs: Long
)

@Dao
interface ReadingProgressDao {
    // Explicit columns, newest first (review 23 Dec 2026: no
    // unbounded star-selects). The observe Flow is bounded at
    // 5000, far above the local caps (500 progress / 1000 meta).
    // getAll/getByType below deliberately have NO limit: they feed
    // full-state hydration whose mirror replace deletes every row
    // before reinserting the winner map, so a truncated read
    // would permanently delete the rows past the limit.
    @Query(
        "SELECT itemId, itemType, currentChapter, totalChapters, " +
            "lastReadText, updatedAtMs FROM reading_progress " +
            "ORDER BY updatedAtMs DESC LIMIT 5000"
    )
    fun observeAll(): Flow<List<ReadingProgressEntity>>

    @Query(
        "SELECT itemId, itemType, currentChapter, totalChapters, " +
            "lastReadText, updatedAtMs FROM reading_progress " +
            "ORDER BY updatedAtMs DESC"
    )
    suspend fun getAll(): List<ReadingProgressEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ReadingProgressEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(entities: List<ReadingProgressEntity>)

    @Query("DELETE FROM reading_progress WHERE itemId = :itemId")
    suspend fun delete(itemId: String)

    @Query("DELETE FROM reading_progress")
    suspend fun deleteAll()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<ReadingProgressEntity>)

    /** Full-state replace, atomic: removals and clear-all mirror too. */
    @Transaction
    suspend fun replaceAll(entities: List<ReadingProgressEntity>) {
        deleteAll()
        if (entities.isNotEmpty()) upsertAll(entities)
    }
}

@Entity(tableName = "bookshelves", primaryKeys = ["itemId", "itemType"])
data class BookshelfEntity(
    val itemId: String,
    val itemType: String,
    val shelf: String,
    val updatedAtMs: Long
)

@Dao
interface BookshelfDao {
    @Query(
        "SELECT itemId, itemType, shelf, updatedAtMs FROM bookshelves " +
            "WHERE itemType = :itemType " +
            "ORDER BY updatedAtMs DESC LIMIT 5000"
    )
    fun observeByType(itemType: String): Flow<List<BookshelfEntity>>

    @Query(
        "SELECT itemId, itemType, shelf, updatedAtMs FROM bookshelves " +
            "WHERE itemType = :itemType " +
            "ORDER BY updatedAtMs DESC"
    )
    suspend fun getByType(itemType: String): List<BookshelfEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: BookshelfEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(entities: List<BookshelfEntity>)

    @Query("DELETE FROM bookshelves WHERE itemId = :itemId AND itemType = :itemType")
    suspend fun delete(itemId: String, itemType: String)

    @Query("DELETE FROM bookshelves WHERE itemType = :itemType")
    suspend fun deleteByType(itemType: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<BookshelfEntity>)

    /** Full-state replace for one type, atomic: a failure keeps the old rows. */
    @Transaction
    suspend fun replaceByType(itemType: String, entities: List<BookshelfEntity>) {
        deleteByType(itemType)
        if (entities.isNotEmpty()) upsertAll(entities)
    }
}

@Database(
    entities = [ReadingProgressEntity::class, BookshelfEntity::class],
    version = 2,
    exportSchema = true
)
abstract class LiterateDatabase : RoomDatabase() {
    abstract fun readingProgressDao(): ReadingProgressDao
    abstract fun bookshelfDao(): BookshelfDao

    companion object {
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `bookshelves` (" +
                        "`itemId` TEXT NOT NULL, `itemType` TEXT NOT NULL, " +
                        "`shelf` TEXT NOT NULL, `updatedAtMs` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`itemId`, `itemType`))"
                )
            }
        }

        @Volatile private var instance: LiterateDatabase? = null

        fun get(context: Context): LiterateDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    LiterateDatabase::class.java,
                    "literate.db"
                ).addMigrations(MIGRATION_1_2).build().also { instance = it }
            }
    }
}
