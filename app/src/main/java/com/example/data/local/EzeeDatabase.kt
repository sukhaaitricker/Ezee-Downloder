package com.example.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadDao {
    @Query("SELECT * FROM download_records ORDER BY createdAt DESC")
    fun observeAllDownloads(): Flow<List<DownloadRecordEntity>>

    @Query("SELECT * FROM download_records WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DownloadRecordEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(record: DownloadRecordEntity)

    @Query(
        "UPDATE download_records SET downloadedBytes = :downloadedBytes, fileSizeBytes = :totalBytes, " +
            "speedBytesPerSec = :speedBytesPerSec, status = :status WHERE id = :id"
    )
    suspend fun updateProgress(
        id: String,
        downloadedBytes: Long,
        totalBytes: Long,
        speedBytesPerSec: Long,
        status: String
    )

    @Query(
        "UPDATE download_records SET status = :status, localUri = :localUri, " +
            "downloadedBytes = :finalSize, fileSizeBytes = :finalSize, speedBytesPerSec = 0, errorMessage = NULL WHERE id = :id"
    )
    suspend fun markCompleted(id: String, status: String, localUri: String, finalSize: Long)

    @Query(
        "UPDATE download_records SET status = :status, speedBytesPerSec = 0, errorMessage = :errorMessage WHERE id = :id"
    )
    suspend fun markFailedOrCancelled(id: String, status: String, errorMessage: String?)

    @Query("UPDATE download_records SET favorite = :favorite WHERE id = :id")
    suspend fun setFavorite(id: String, favorite: Boolean)

    @Query("DELETE FROM download_records WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM download_records WHERE status = 'COMPLETED'")
    suspend fun clearCompleted()
}

@Dao
interface BookmarkDao {
    @Query("SELECT * FROM bookmarks ORDER BY createdAt DESC")
    fun observeAllBookmarks(): Flow<List<BookmarkEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(bookmark: BookmarkEntity)

    @Query("DELETE FROM bookmarks WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Database(
    entities = [DownloadRecordEntity::class, BookmarkEntity::class],
    version = 1,
    exportSchema = false
)
abstract class EzeeDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao
    abstract fun bookmarkDao(): BookmarkDao

    companion object {
        @Volatile
        private var INSTANCE: EzeeDatabase? = null

        fun getInstance(context: Context): EzeeDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    EzeeDatabase::class.java,
                    "ezee_downloader.db"
                ).fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
