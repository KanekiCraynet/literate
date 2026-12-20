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
    @Query("SELECT * FROM reading_progress")
    fun observeAll(): Flow<List<ReadingProgressEntity>>

    @Query("SELECT * FROM reading_progress")
    suspend fun getAll(): List<ReadingProgressEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ReadingProgressEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(entities: List<ReadingProgressEntity>)

    @Query("DELETE FROM reading_progress WHERE itemId = :itemId")
    suspend fun delete(itemId: String)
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
    @Query("SELECT * FROM bookshelves WHERE itemType = :itemType")
    fun observeByType(itemType: String): Flow<List<BookshelfEntity>>

    @Query("SELECT * FROM bookshelves WHERE itemType = :itemType")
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

@Entity(tableName = "catalog_cache", primaryKeys = ["cacheKey", "itemId"])
data class CatalogCacheEntity(
    val cacheKey: String,
    val position: Int,
    val itemId: String,
    val title: String,
    val type: String,
    val path: String,
    val coverUrl: String,
    val status: String,
    val genresJson: String,
    val estimatedChapters: Int,
    val updatedAtMs: Long
)

@Dao
interface CatalogCacheDao {
    @Query("SELECT * FROM catalog_cache WHERE cacheKey = :cacheKey ORDER BY position ASC")
    suspend fun getByKey(cacheKey: String): List<CatalogCacheEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<CatalogCacheEntity>)

    @Query("DELETE FROM catalog_cache WHERE cacheKey = :cacheKey")
    suspend fun deleteByKey(cacheKey: String)

    @Query("DELETE FROM catalog_cache WHERE updatedAtMs < :cutoffMs")
    suspend fun deleteOlderThan(cutoffMs: Long)

    /** Full replace for one catalog key, atomic. */
    @Transaction
    suspend fun replaceByKey(cacheKey: String, entities: List<CatalogCacheEntity>) {
        deleteByKey(cacheKey)
        if (entities.isNotEmpty()) upsertAll(entities)
    }
}

@Database(
    entities = [
        ReadingProgressEntity::class,
        BookshelfEntity::class,
        CatalogCacheEntity::class
    ],
    version = 3,
    exportSchema = true
)
abstract class LiterateDatabase : RoomDatabase() {
    abstract fun readingProgressDao(): ReadingProgressDao
    abstract fun bookshelfDao(): BookshelfDao
    abstract fun catalogCacheDao(): CatalogCacheDao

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

        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `catalog_cache` (" +
                        "`cacheKey` TEXT NOT NULL, `position` INTEGER NOT NULL, " +
                        "`itemId` TEXT NOT NULL, `title` TEXT NOT NULL, " +
                        "`type` TEXT NOT NULL, `path` TEXT NOT NULL, " +
                        "`coverUrl` TEXT NOT NULL, `status` TEXT NOT NULL, " +
                        "`genresJson` TEXT NOT NULL, " +
                        "`estimatedChapters` INTEGER NOT NULL, " +
                        "`updatedAtMs` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`cacheKey`, `itemId`))"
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
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3).build().also { instance = it }
            }
    }
}
