package dev.ian.noticlaw.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AuditLogDao {

    @Insert
    suspend fun insert(log: AuditLogEntity): Long

    @Query("SELECT forwardDetail FROM audit_log WHERE id = :id")
    suspend fun getForwardDetail(id: Long): String?

    @Query("UPDATE audit_log SET forwardStatus = :status, forwardDetail = :detail WHERE id = :id")
    suspend fun updateForward(id: Long, status: String?, detail: String?)

    @Query(
        "UPDATE audit_log SET verdict = :verdict, requestedAction = :requestedAction, " +
            "decisionSource = :decisionSource, confidence = :confidence, reason = :reason, " +
            "fallbackReason = :fallbackReason, responseBody = :summary, " +
            "modelDurationMillis = :modelDurationMillis WHERE id = :id"
    )
    suspend fun updateDecision(
        id: Long,
        verdict: String,
        requestedAction: String,
        decisionSource: String,
        confidence: Float,
        reason: String,
        fallbackReason: String?,
        summary: String?,
        modelDurationMillis: Long?
    )

    @Query(
        "UPDATE audit_log SET forwardTargets = :targets, forwardStatus = :status, " +
            "forwardDetail = :detail WHERE id = :id"
    )
    suspend fun updateForwardPlan(id: Long, targets: String, status: String, detail: String)

    @Query("UPDATE audit_log SET pluginTrace = :pluginTrace WHERE id = :id")
    suspend fun updatePluginTrace(id: Long, pluginTrace: String?)

    @Query("SELECT * FROM audit_log ORDER BY timestamp DESC LIMIT :limit OFFSET :offset")
    suspend fun getPage(limit: Int, offset: Int): List<AuditLogEntity>

    @Query("SELECT * FROM audit_log ORDER BY timestamp ASC, id ASC")
    suspend fun getAllForExport(): List<AuditLogEntity>

    @Query("SELECT * FROM audit_log ORDER BY timestamp DESC")
    fun observeAll(): Flow<List<AuditLogEntity>>

    @Query("SELECT COUNT(*) FROM audit_log")
    fun count(): Flow<Int>

    @Query("SELECT COUNT(*) FROM audit_log WHERE verdict = 'LOW'")
    fun noiseCount(): Flow<Int>
}
