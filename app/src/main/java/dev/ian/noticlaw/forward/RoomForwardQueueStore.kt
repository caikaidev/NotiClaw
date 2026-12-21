package dev.ian.noticlaw.forward

import dev.ian.noticlaw.data.local.ForwardQueueDao
import dev.ian.noticlaw.data.local.ForwardQueueEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class RoomForwardQueueStore(private val dao: ForwardQueueDao) : ForwardQueueStore {
    override suspend fun insert(item: ForwardQueueItem): Long = dao.insert(item.toEntity())

    override suspend fun update(item: ForwardQueueItem) = dao.update(item.toEntity())

    override suspend fun get(id: Long): ForwardQueueItem? = dao.get(id)?.toItem()

    override suspend fun findByHash(
        contentHash: String,
        target: ForwardTargetType,
        since: Long
    ): List<ForwardQueueItem> = dao.findByHash(contentHash, target.name, since).mapNotNull { it.toItem() }

    override suspend fun inStates(states: Set<ForwardQueueState>): List<ForwardQueueItem> =
        dao.inStates(states.map { it.name }).mapNotNull { it.toItem() }

    override suspend fun deleteUpdatedBefore(states: Set<ForwardQueueState>, cutoff: Long): Int =
        dao.deleteUpdatedBefore(states.map { it.name }, cutoff)

    fun observeCounts(): Flow<ForwardQueueCounts> = dao.observeStateCounts().map { rows ->
        val byState = rows.associate { it.state to it.count }
        ForwardQueueCounts(
            pending = byState[ForwardQueueState.PENDING.name] ?: 0,
            parked = byState[ForwardQueueState.PARKED.name] ?: 0,
            failed = byState[ForwardQueueState.FAILED.name] ?: 0
        )
    }

    private fun ForwardQueueItem.toEntity() = ForwardQueueEntity(
        id = id,
        auditId = auditId,
        target = target.name,
        contentHash = contentHash,
        notificationKey = notificationKey,
        highPriority = highPriority,
        state = state.name,
        attempts = attempts,
        rounds = rounds,
        nextAttemptAt = nextAttemptAt,
        createdAt = createdAt,
        updatedAt = updatedAt,
        lastError = lastError?.take(MAX_ERROR_CHARS),
        title = message.title,
        body = message.body.take(MAX_BODY_CHARS),
        sender = message.sender,
        packageName = message.packageName,
        appName = message.appName,
        messageTimestamp = message.timestamp,
        simSlot = message.simSlot,
        source = message.source.name,
        chargeKind = message.charge?.kind?.name,
        chargeAmount = message.charge?.amount,
        chargeMerchant = message.charge?.merchant,
        chargeKeyword = message.charge?.matchedKeyword
    )

    /** Rows with an unknown target or state (from a newer version) are ignored. */
    private fun ForwardQueueEntity.toItem(): ForwardQueueItem? {
        val parsedTarget = runCatching { ForwardTargetType.valueOf(target) }.getOrNull() ?: return null
        val parsedState = runCatching { ForwardQueueState.valueOf(state) }.getOrNull() ?: return null
        return ForwardQueueItem(
            id = id,
            auditId = auditId,
            target = parsedTarget,
            message = ForwardMessage(
                title = title,
                body = body,
                sender = sender,
                packageName = packageName,
                appName = appName,
                timestamp = messageTimestamp,
                simSlot = simSlot,
                source = runCatching { ForwardSource.valueOf(source) }.getOrDefault(ForwardSource.NOTIFICATION),
                notificationKey = notificationKey,
                charge = ForwardWorkData.decodeCharge(chargeKind, chargeAmount, chargeMerchant, chargeKeyword)
            ),
            contentHash = contentHash,
            notificationKey = notificationKey,
            highPriority = highPriority,
            state = parsedState,
            attempts = attempts,
            rounds = rounds,
            nextAttemptAt = nextAttemptAt,
            createdAt = createdAt,
            updatedAt = updatedAt,
            lastError = lastError
        )
    }

    private companion object {
        const val MAX_BODY_CHARS = 4000
        const val MAX_ERROR_CHARS = 120
    }
}
