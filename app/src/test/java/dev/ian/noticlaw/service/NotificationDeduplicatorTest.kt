package dev.ian.noticlaw.service

import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.notification.ObservationStatus
import dev.ian.noticlaw.forward.SmsNotifications
import dev.ian.noticlaw.testNotification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationDeduplicatorTest {

    private var now = 1_000_000L

    private fun sample(
        key: String,
        packageName: String = "com.tencent.mm",
        appName: String = "WeChat",
        title: String? = "Alex",
        body: String? = "Hello",
        status: ObservationStatus = ObservationStatus.COMPLETE,
        postedAt: Long = now
    ): NormalizedNotification = testNotification(
        status = status,
        packageName = packageName,
        title = title,
        body = body
    ).copy(
        key = key,
        appName = appName,
        postedAt = postedAt
    )

    @Test
    fun deduplicatesDualChannelSmsWithDifferentSendersAndTruncatedPreview() {
        val dedup = NotificationDeduplicator(clock = { now })

        val smsBroadcast = SmsNotifications.from(
            sender = "10086",
            body = "您的快递已到达小区西门菜鸟驿站，请凭取件码在今晚八点前取件。",
            receivedAt = now - 500L,
            simSlot = 0
        )
        assertNull(dedup.tryAcquire(smsBroadcast, isSmsSource = true))

        // 1.5s later, system SMS app posts a notification with contact name and truncated body.
        now += 1_500L
        val mmsNotification = sample(
            key = "0|com.android.mms|12|null|1000",
            packageName = "com.android.mms",
            appName = "信息",
            title = "中国移动",
            body = "[1条] 菜鸟驿站: 您的快递已到达小区西门菜鸟驿站...",
            postedAt = now
        )
        assertEquals(
            DeduplicationReason.CROSS_CHANNEL_SMS,
            dedup.tryAcquire(mmsNotification, isSmsSource = true)
        )
    }

    @Test
    fun suppressesExactReplayAcrossProcessRestartAndPackageUpdate() {
        val sharedStore = InMemoryNotificationDeduplicatorStore()
        val firstProcess = NotificationDeduplicator(store = sharedStore, clock = { now })

        val original = sample(
            key = "0|com.tencent.mm|42|null|1000",
            packageName = "com.tencent.mm",
            title = "Alex",
            body = "明天上午十点开评审会",
            postedAt = now
        )
        assertNull(firstProcess.tryAcquire(original, isSmsSource = false))

        // Verify persisted records contain no raw user content.
        val savedRecords = sharedStore.load()
        assertEquals(1, savedRecords.size)
        assertFalse(savedRecords.single().toString().contains("明天上午十点开评审会"))

        // Simulate process death / MY_PACKAGE_REPLACED 20 minutes later, followed by replay.
        now += 20 * 60 * 1000L
        val restartedProcess = NotificationDeduplicator(store = sharedStore, clock = { now })
        assertEquals(
            DeduplicationReason.EXACT_KEY_POST_TIME_REPLAY,
            restartedProcess.tryAcquire(original, isSmsSource = false)
        )

        // A genuinely new message on the same key with new content is still accepted.
        val newMessage = original.copy(
            body = "评审会改到十一点了",
            postedAt = now
        )
        assertNull(restartedProcess.tryAcquire(newMessage, isSmsSource = false))
    }

    @Test
    fun seedsFromExistingRawNotificationHistoryOnFirstUpgrade() {
        val dedup = NotificationDeduplicator(clock = { now })
        dedup.seedFromRawHistory(
            listOf(
                RawHistorySeed(
                    notificationKey = "0|com.tencent.mm|7|null|1000",
                    packageName = "com.tencent.mm",
                    isSmsSource = false,
                    content = "快递已经放到驿站了",
                    observationStatus = ObservationStatus.COMPLETE.name,
                    postedAt = now - 30_000L,
                    capturedAt = now - 29_500L
                )
            )
        )

        val replayed = sample(
            key = "0|com.tencent.mm|7|null|1000",
            packageName = "com.tencent.mm",
            body = "快递已经放到驿站了",
            postedAt = now - 30_000L
        )
        assertEquals(
            DeduplicationReason.EXACT_KEY_POST_TIME_REPLAY,
            dedup.tryAcquire(replayed, isSmsSource = false)
        )
    }

    @Test
    fun suppressesSameKeyIdenticalRepostWithinWindowAndAllowsLaterRepeat() {
        val dedup = NotificationDeduplicator(clock = { now })
        val first = sample(
            key = "0|com.tencent.mm|9|null|1000",
            body = "好的，马上出发",
            postedAt = now
        )
        assertNull(dedup.tryAcquire(first, isSmsSource = false))

        now += 5_000L
        val repostWithBumpedTime = first.copy(postedAt = now)
        assertEquals(
            DeduplicationReason.SAME_KEY_SAME_CONTENT,
            dedup.tryAcquire(repostWithBumpedTime, isSmsSource = false)
        )

        now += NotificationDeduplicator.SAME_KEY_CONTENT_WINDOW_MILLIS + 1_000L
        val laterRepeat = first.copy(postedAt = now)
        assertNull(dedup.tryAcquire(laterRepeat, isSmsSource = false))
    }

    @Test
    fun failsOpenOnNewRedactedNotificationsWhileBlockingExactReplays() {
        val dedup = NotificationDeduplicator(clock = { now })
        val firstHidden = sample(
            key = "0|com.tencent.mm|99|null|1000",
            title = "WeChat",
            body = null,
            status = ObservationStatus.REDACTED,
            postedAt = now
        )
        assertNull(dedup.tryAcquire(firstHidden, isSmsSource = false))

        // Exact replay (same key + same postedAt) is blocked.
        now += 2_000L
        assertEquals(
            DeduplicationReason.EXACT_KEY_POST_TIME_REPLAY,
            dedup.tryAcquire(firstHidden, isSmsSource = false)
        )

        // New redacted notification with a new postedAt fails open and is allowed.
        val secondHidden = firstHidden.copy(postedAt = now)
        assertNull(dedup.tryAcquire(secondHidden, isSmsSource = false))
    }

    @Test
    fun detectsStaleRebindReplayOnlyRightAfterListenerConnects() {
        val connectedAt = 500_000L
        // Notification posted 5 minutes before bind, replayed 2s after bind -> stale replay.
        assertTrue(
            NotificationDeduplicator.isStaleRebindReplay(
                postedAt = connectedAt - 5 * 60 * 1000L,
                listenerConnectedAt = connectedAt,
                now = connectedAt + 2_000L
            )
        )
        // Notification posted 10s before bind (arrived during app restart) -> NOT stale.
        assertFalse(
            NotificationDeduplicator.isStaleRebindReplay(
                postedAt = connectedAt - 10_000L,
                listenerConnectedAt = connectedAt,
                now = connectedAt + 2_000L
            )
        )
        // After rebind grace window expires, never suppresses.
        assertFalse(
            NotificationDeduplicator.isStaleRebindReplay(
                postedAt = connectedAt - 5 * 60 * 1000L,
                listenerConnectedAt = connectedAt,
                now = connectedAt + NotificationDeduplicator.REBIND_GRACE_WINDOW_MILLIS + 5_000L
            )
        )
    }

    @Test
    fun deduplicatesSamePackageCrossKeyGroupSummaryAndChildDuplicate() {
        val dedup = NotificationDeduplicator(clock = { now })
        val child = sample(
            key = "0|org.telegram.messenger|101|null|1000",
            packageName = "org.telegram.messenger",
            body = "Release build succeeded on staging",
            postedAt = now
        )
        assertNull(dedup.tryAcquire(child, isSmsSource = false))

        now += 500L
        val summary = child.copy(key = "0|org.telegram.messenger|0|summary|1000")
        assertEquals(
            DeduplicationReason.SAME_PACKAGE_CROSS_KEY,
            dedup.tryAcquire(summary, isSmsSource = false)
        )
    }
}
