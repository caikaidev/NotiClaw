package dev.ian.noticlaw.domain

/**
 * Core domain representation of an intercepted notification.
 */
data class NotificationData(
    val key: String,
    val packageName: String,
    val title: String,
    val text: String,
    val timestamp: Long = System.currentTimeMillis()
)
