package dev.ian.noticlaw.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Stores the raw, exact text extracted from intercepted notifications.
 * This table is used so we can later group and analyze raw data per app,
 * rather than polluting the LLM AuditLog.
 */
@Entity(tableName = "raw_notifications")
data class RawNotificationEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val packageName: String,
    val appName: String? = null,
    val title: String?,
    val content: String, // 聚合了 text, bigText, subText, lines 等全量数据
    val timestamp: Long = System.currentTimeMillis()
)
