package dev.ian.noticlaw.forward

class FakeDeviceStateSource(
    var locked: Boolean = false,
    var interactive: Boolean = true,
    var awaySince: Long? = null,
    var lastUnlockAt: Long? = null,
    val handledKeys: MutableSet<String> = mutableSetOf()
) : DeviceStateSource {
    override fun isKeyguardLocked() = locked
    override fun isInteractive() = interactive
    override fun awaySinceMillis() = awaySince
    override fun lastUnlockAtMillis() = lastUnlockAt
    override fun wasHandledByUser(notificationKey: String) = notificationKey in handledKeys
}

fun forwardMessage(
    body: String = "Your code is 123456",
    sender: String? = "10086",
    packageName: String = "com.android.messaging"
) = ForwardMessage(
    title = sender,
    body = body,
    sender = sender,
    packageName = packageName,
    appName = "Messages",
    timestamp = 1_000L
)

/** Map-backed [ForwardQueueStore] that behaves like the Room table for tests. */
class InMemoryForwardQueueStore : ForwardQueueStore {
    private val rows = linkedMapOf<Long, ForwardQueueItem>()
    private var nextId = 1L

    override suspend fun insert(item: ForwardQueueItem): Long {
        val id = nextId++
        rows[id] = item.copy(id = id)
        return id
    }

    override suspend fun update(item: ForwardQueueItem) {
        rows[item.id] = item
    }

    override suspend fun get(id: Long): ForwardQueueItem? = rows[id]

    override suspend fun findByHash(
        contentHash: String,
        target: ForwardTargetType,
        since: Long
    ): List<ForwardQueueItem> =
        rows.values.filter { it.contentHash == contentHash && it.target == target && it.createdAt >= since }

    override suspend fun inStates(states: Set<ForwardQueueState>): List<ForwardQueueItem> =
        rows.values.filter { it.state in states }.sortedBy { it.createdAt }

    override suspend fun deleteUpdatedBefore(states: Set<ForwardQueueState>, cutoff: Long): Int {
        val doomed = rows.values.filter { it.state in states && it.updatedAt < cutoff }.map { it.id }
        doomed.forEach(rows::remove)
        return doomed.size
    }
}
