package com.literate.novel.data.db

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction

/**
 * Disposable catalog cache, deliberately NOT part of literate.db:
 * advancing the user-data schema for a cache would make a rollback to
 * the previous app version fail to open reading progress and
 * bookshelves. This database can be wiped on any schema change.
 */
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
    // LIMIT matches CatalogCache.MAX_ROWS_PER_KEY (300): the read
    // can never return more than the write path stores.
    @Query(
        "SELECT cacheKey, position, itemId, title, type, path, " +
            "coverUrl, status, genresJson, estimatedChapters, " +
            "updatedAtMs FROM catalog_cache " +
            "WHERE cacheKey = :cacheKey ORDER BY position ASC LIMIT 300"
    )
    suspend fun getByKey(cacheKey: String): List<CatalogCacheEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<CatalogCacheEntity>)

    @Query("DELETE FROM catalog_cache WHERE cacheKey = :cacheKey")
    suspend fun deleteByKey(cacheKey: String)

    @Query("DELETE FROM catalog_cache WHERE updatedAtMs < :cutoffMs")
    suspend fun deleteOlderThan(cutoffMs: Long)

    /** Adult rows must not outlive a locked gate: comic
     * prefixes plus whole-gated/per-title adult novel
     * prefixes (lnai_/kk_/syo_/iw_, audit 23 Dec 2026).
     * Per-title adult ids under other prefixes are filtered
     * on read via AgeGate.isAdultItem. */
    @Query(
        "DELETE FROM catalog_cache WHERE " +
            "substr(itemId, 1, 3) IN ('nh_', 'ms_', 'kk_', 'iw_') " +
            "OR substr(itemId, 1, 4) = 'syo_' " +
            "OR substr(itemId, 1, 5) = 'lnai_'"
    )
    suspend fun deleteAdultItems()

    /** Full replace for one catalog key, atomic. */
    @Transaction
    suspend fun replaceByKey(cacheKey: String, entities: List<CatalogCacheEntity>) {
        deleteByKey(cacheKey)
        if (entities.isNotEmpty()) upsertAll(entities)
    }
}

@Database(
    entities = [CatalogCacheEntity::class],
    version = 1,
    exportSchema = true
)
abstract class CatalogCacheDatabase : RoomDatabase() {
    abstract fun catalogCacheDao(): CatalogCacheDao

    companion object {
        @Volatile private var instance: CatalogCacheDatabase? = null

        fun get(context: Context): CatalogCacheDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    CatalogCacheDatabase::class.java,
                    "catalog-cache.db"
                ).fallbackToDestructiveMigration(true).build()
                    .also { instance = it }
            }
    }
}
