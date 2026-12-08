package dev.ian.noticlaw.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "audit_log")
data class AuditLogEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val notificationKey: String? = null,
    val rawNotificationId: Long? = null,
    val packageName: String,
    val title: String? = null,
    val text: String? = null,
    val pluginName: String? = null,
    val requestBody: String? = null,
    val responseBody: String? = null,
    val verdict: String? = null,
    val requestedAction: String? = null,
    val actionTaken: String? = null,
    val observationStatus: String = "UNKNOWN",
    val decisionSource: String? = null,
    val confidence: Float? = null,
    val reason: String? = null,
    val fallbackReason: String? = null,
    val processingStartedAt: Long? = null,
    val processingDurationMillis: Long? = null,
    val modelDurationMillis: Long? = null,
    val forwardTargets: String? = null,
    val forwardStatus: String? = null,
    val forwardDetail: String? = null,
    val pluginTrace: String? = null,
    val timestamp: Long = System.currentTimeMillis()
)
