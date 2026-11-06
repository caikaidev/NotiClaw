package dev.ian.noticlaw.forward

import androidx.work.Data
import androidx.work.workDataOf

data class ForwardWork(
    val message: ForwardMessage,
    val target: ForwardTargetType,
    val auditId: Long
)

object ForwardWorkData {
    const val MAX_BODY_CHARS = 2000
    private const val MAX_FIELD_CHARS = 200
    private const val NO_SLOT = -1

    fun encode(message: ForwardMessage, target: ForwardTargetType, auditId: Long): Data =
        workDataOf(
            "target" to target.name,
            "auditId" to auditId,
            "title" to message.title?.take(MAX_FIELD_CHARS),
            "body" to message.body.take(MAX_BODY_CHARS),
            "sender" to message.sender?.take(MAX_FIELD_CHARS),
            "package" to message.packageName,
            "app" to message.appName?.take(MAX_FIELD_CHARS),
            "timestamp" to message.timestamp,
            "simSlot" to (message.simSlot ?: NO_SLOT),
            "source" to message.source.name,
            "key" to message.notificationKey
        )

    fun decode(data: Data): ForwardWork? {
        val target = data.getString("target")
            ?.let { runCatching { ForwardTargetType.valueOf(it) }.getOrNull() }
            ?: return null
        val body = data.getString("body") ?: return null
        return ForwardWork(
            message = ForwardMessage(
                title = data.getString("title"),
                body = body,
                sender = data.getString("sender"),
                packageName = data.getString("package").orEmpty(),
                appName = data.getString("app"),
                timestamp = data.getLong("timestamp", 0L),
                simSlot = data.getInt("simSlot", NO_SLOT).takeIf { it != NO_SLOT },
                source = data.getString("source")
                    ?.let { runCatching { ForwardSource.valueOf(it) }.getOrNull() }
                    ?: ForwardSource.NOTIFICATION,
                notificationKey = data.getString("key")
            ),
            target = target,
            auditId = data.getLong("auditId", 0L)
        )
    }
}
