package dev.ian.noticlaw.forward

import androidx.room.withTransaction
import dev.ian.noticlaw.data.local.NotiClawDatabase

class ForwardAuditRecorder(private val database: NotiClawDatabase) {
    /** Read-modify-write in one transaction: targets finish concurrently. */
    suspend fun record(
        auditId: Long,
        target: ForwardTargetType,
        status: ForwardStatus,
        reason: String? = null
    ) {
        if (auditId <= 0) return
        val dao = database.auditLogDao()
        database.withTransaction {
            val detail = ForwardAuditState.update(
                dao.getForwardDetail(auditId),
                target,
                status,
                reason
            )
            dao.updateForward(
                id = auditId,
                status = ForwardAuditState.aggregate(detail)?.name,
                detail = detail
            )
        }
    }
}
