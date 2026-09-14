package dev.ian.noticlaw.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "audit_log")
data class AuditLogEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val packageName: String,
    val title: String? = null,
    val text: String? = null,
    val pluginName: String? = null,
    val requestBody: String? = null,
    val responseBody: String? = null,
    val verdict: String? = null,
    val actionTaken: String? = null,
    val observationStatus: String = "UNKNOWN",
    val decisionSource: String? = null,
    val confidence: Float? = null,
    val reason: String? = null,
    val fallbackReason: String? = null,
    val timestamp: Long = System.currentTimeMillis()
)
