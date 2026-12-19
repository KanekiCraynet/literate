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

@Database(entities = [ReadingProgressEntity::class], version = 1, exportSchema = true)
abstract class LiterateDatabase : RoomDatabase() {
    abstract fun readingProgressDao(): ReadingProgressDao

    companion object {
        @Volatile private var instance: LiterateDatabase? = null

        fun get(context: Context): LiterateDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    LiterateDatabase::class.java,
                    "literate.db"
                ).build().also { instance = it }
            }
    }
}
