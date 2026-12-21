package dev.ian.noticlaw.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Local outbox row for one forward target; see `ForwardRetryQueue`. */
@Entity(
    tableName = "forward_queue",
    indices = [
        Index(value = ["contentHash", "target"]),
        Index(value = ["state"])
    ]
)
data class ForwardQueueEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val auditId: Long,
    val target: String,
    val contentHash: String,
    val notificationKey: String?,
    val highPriority: Boolean,
    val state: String,
    val attempts: Int,
    val rounds: Int,
    val nextAttemptAt: Long,
    val createdAt: Long,
    val updatedAt: Long,
    val lastError: String?,
    val title: String?,
    val body: String,
    val sender: String?,
    val packageName: String,
    val appName: String?,
    val messageTimestamp: Long,
    val simSlot: Int?,
    val source: String,
    val chargeKind: String?,
    val chargeAmount: String?,
    val chargeMerchant: String?,
    val chargeKeyword: String?
) {
    override fun toString(): String = "ForwardQueueEntity(id=$id, target=$target, state=$state)"
}
