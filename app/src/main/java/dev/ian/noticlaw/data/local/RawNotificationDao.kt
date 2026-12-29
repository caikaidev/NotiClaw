package dev.ian.noticlaw.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * Data Access Object for raw, app-grouped intercepted notifications.
 */
@Dao
interface RawNotificationDao {
    
    @Insert
    suspend fun insert(rawNotification: RawNotificationEntity): Long

    @Query("SELECT * FROM raw_notifications ORDER BY timestamp DESC")
    fun observeAll(): Flow<List<RawNotificationEntity>>

    @Query("SELECT * FROM raw_notifications ORDER BY timestamp ASC, id ASC")
    suspend fun getAllForExport(): List<RawNotificationEntity>

    @Query("SELECT * FROM raw_notifications ORDER BY id DESC LIMIT :limit")
    suspend fun getRecentForDedup(limit: Int = 200): List<RawNotificationEntity>

    @Query("SELECT * FROM raw_notifications WHERE packageName = :packageName ORDER BY timestamp DESC")
    fun observeByPackage(packageName: String): Flow<List<RawNotificationEntity>>

    @Query("SELECT packageName, COUNT(*) as count FROM raw_notifications GROUP BY packageName ORDER BY count DESC")
    fun getPackageStats(): Flow<List<PackageStat>>

    @Query("SELECT COUNT(*) FROM raw_notifications")
    fun totalCount(): Flow<Int>
}

/**
 * Pojo for grouped stats
 */
data class PackageStat(
    val packageName: String,
    val count: Int
)
