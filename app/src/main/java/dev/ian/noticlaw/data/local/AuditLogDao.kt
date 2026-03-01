package dev.ian.noticlaw.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AuditLogDao {

    @Insert
    suspend fun insert(log: AuditLogEntity)

    @Query("SELECT * FROM audit_log ORDER BY timestamp DESC LIMIT :limit OFFSET :offset")
    suspend fun getPage(limit: Int, offset: Int): List<AuditLogEntity>

    @Query("SELECT * FROM audit_log ORDER BY timestamp DESC")
    fun observeAll(): Flow<List<AuditLogEntity>>

    @Query("SELECT COUNT(*) FROM audit_log")
    fun count(): Flow<Int>

    @Query("SELECT COUNT(*) FROM audit_log WHERE verdict = 'Noise' OR verdict = 'Irrelevant'")
    fun noiseCount(): Flow<Int>
}
