package dev.ian.noticlaw.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** A labeled notification / SMS sample kept on the device for local export only. */
@Entity(
    tableName = "message_samples",
    indices = [
        Index(value = ["fingerprint"], unique = true),
        Index(value = ["postedAt"])
    ]
)
data class MessageSampleEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val fingerprint: String,
    val source: String,
    val packageName: String,
    val appName: String?,
    val sender: String?,
    val title: String?,
    val body: String,
    /** Comma-separated `MessageLabel` codes. */
    val labels: String,
    val chargeAmount: String?,
    val chargeMerchant: String?,
    val simSlot: Int?,
    val postedAt: Long,
    val collectedAt: Long
) {
    override fun toString(): String = "MessageSampleEntity(id=$id, labels=$labels)"
}

data class LabelCount(val labels: String, val count: Int)
