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
    val timestamp: Long = System.currentTimeMillis()
)
