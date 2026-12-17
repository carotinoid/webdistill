package com.webdistill.client.db

import androidx.room.*

@Entity(tableName = "cached_pages")
data class CachedPageEntity(
    @PrimaryKey val url: String,
    val pageId: Int,
    val title: String,
    val irJson: String,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "partial_jobs")
data class PartialJobEntity(
    @PrimaryKey val jobId: Int,
    val totalSize: Int,
    val contentType: String,
    val receivedBytes: ByteArray,
    val updatedAt: Long = System.currentTimeMillis()
)

@Dao
interface CacheDao {
    @Query("SELECT * FROM cached_pages WHERE url = :url LIMIT 1")
    suspend fun getPage(url: String): CachedPageEntity?

    @Query("SELECT * FROM cached_pages ORDER BY updatedAt DESC LIMIT 50")
    suspend fun getRecentPages(): List<CachedPageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPage(page: CachedPageEntity)

    @Query("SELECT * FROM partial_jobs")
    suspend fun getPendingJobs(): List<PartialJobEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPartialJob(job: PartialJobEntity)

    @Query("DELETE FROM partial_jobs WHERE jobId = :jobId")
    suspend fun deletePartialJob(jobId: Int)
}

@Database(entities = [CachedPageEntity::class, PartialJobEntity::class], version = 1)
abstract class CacheDatabase : RoomDatabase() {
    abstract fun cacheDao(): CacheDao
}
