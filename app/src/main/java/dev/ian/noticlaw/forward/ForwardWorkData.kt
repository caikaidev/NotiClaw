package dev.ian.noticlaw.forward

import androidx.work.Data
import androidx.work.workDataOf
import dev.ian.noticlaw.domain.message.ChargeAlert
import dev.ian.noticlaw.domain.message.ChargeKind

data class ForwardWork(
    val message: ForwardMessage,
    val target: ForwardTargetType,
    val auditId: Long,
    /** Row in the local forward queue, or 0 for work enqueued before the queue existed. */
    val queueId: Long = 0L,
    val highPriority: Boolean = false
)

object ForwardWorkData {
    const val MAX_BODY_CHARS = 2000
    private const val MAX_FIELD_CHARS = 200
    private const val NO_SLOT = -1

    fun encode(
        message: ForwardMessage,
        target: ForwardTargetType,
        auditId: Long,
        queueId: Long = 0L,
        highPriority: Boolean = false
    ): Data =
        workDataOf(
            "target" to target.name,
            "auditId" to auditId,
            "queueId" to queueId,
            "highPriority" to highPriority,
            "title" to message.title?.take(MAX_FIELD_CHARS),
            "body" to message.body.take(MAX_BODY_CHARS),
            "sender" to message.sender?.take(MAX_FIELD_CHARS),
            "package" to message.packageName,
            "app" to message.appName?.take(MAX_FIELD_CHARS),
            "timestamp" to message.timestamp,
            "simSlot" to (message.simSlot ?: NO_SLOT),
            "source" to message.source.name,
            "key" to message.notificationKey,
            "chargeKind" to message.charge?.kind?.name,
            "chargeAmount" to message.charge?.amount,
            "chargeMerchant" to message.charge?.merchant?.take(MAX_FIELD_CHARS),
            "chargeKeyword" to message.charge?.matchedKeyword?.take(MAX_FIELD_CHARS)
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
                notificationKey = data.getString("key"),
                charge = decodeCharge(
                    kind = data.getString("chargeKind"),
                    amount = data.getString("chargeAmount"),
                    merchant = data.getString("chargeMerchant"),
                    keyword = data.getString("chargeKeyword")
                )
            ),
            target = target,
            auditId = data.getLong("auditId", 0L),
            queueId = data.getLong("queueId", 0L),
            highPriority = data.getBoolean("highPriority", false)
        )
    }

    internal fun decodeCharge(kind: String?, amount: String?, merchant: String?, keyword: String?): ChargeAlert? {
        val parsed = kind?.let { runCatching { ChargeKind.valueOf(it) }.getOrNull() } ?: return null
        return ChargeAlert(parsed, amount, merchant, keyword.orEmpty())
    }
}
