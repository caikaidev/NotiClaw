package dev.ian.noticlaw.service

import dev.ian.noticlaw.forward.ForwardQueueCounts
import dev.ian.noticlaw.ui.status.StatusCheck
import dev.ian.noticlaw.ui.status.StatusInputs
import dev.ian.noticlaw.ui.status.StatusLevel
import dev.ian.noticlaw.ui.status.StatusReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenerHealthPolicyTest {
    private val processStart = 1_000_000L

    /** State a new process loads from disk: the listener was connected before the restart. */
    private val restartedAfterConnect = ListenerHealthState(
        connected = false,
        lastConnectedAt = processStart - 3_600_000L,
        lastDisconnectedAt = processStart - 7_200_000L,
        processStartedAt = processStart
    )

    @Test
    fun processRestartAfterConnectIsNotReportedAsDisconnected() {
        val now = processStart + 2_000L
        val connection = ListenerHealthPolicy.assess(restartedAfterConnect, now)
        assertEquals(ListenerConnection.CONNECTING, connection)

        val entries = StatusReport.build(inputs(connection))
        assertEquals(StatusLevel.CHECKING, entries.first { it.check == StatusCheck.LISTENER_CONNECTED }.level)
        assertEquals("a listener that is reconnecting is not a pending item", 0, StatusReport.issueCount(entries))
    }

    @Test
    fun listenerCallbackInNewProcessReportsConnected() {
        val reconnected = restartedAfterConnect.copy(connected = true, lastConnectedAt = processStart + 500L)
        assertEquals(
            ListenerConnection.CONNECTED,
            ListenerHealthPolicy.assess(reconnected, processStart + 60_000L)
        )
    }

    @Test
    fun recordedDisconnectStillWarns() {
        val disconnected = ListenerHealthState(
            connected = false,
            lastConnectedAt = processStart - 60_000L,
            lastDisconnectedAt = processStart - 1_000L,
            processStartedAt = processStart
        )
        val connection = ListenerHealthPolicy.assess(disconnected, processStart + 1_000L)
        assertEquals(ListenerConnection.DISCONNECTED, connection)

        val entries = StatusReport.build(inputs(connection))
        assertEquals(StatusLevel.WARNING, entries.first { it.check == StatusCheck.LISTENER_CONNECTED }.level)
        assertEquals(1, StatusReport.issueCount(entries))
    }

    @Test
    fun bindingThatNeverReturnsAfterRestartWarnsOnceGraceEnds() {
        val now = processStart + ListenerHealthPolicy.STARTUP_GRACE_MILLIS + 1L
        assertEquals(ListenerConnection.DISCONNECTED, ListenerHealthPolicy.assess(restartedAfterConnect, now))
    }

    @Test
    fun rebindGivesGracePeriodThenWarns() {
        val requestedAt = processStart + 600_000L
        val rebinding = restartedAfterConnect.copy(lastRebindRequestedAt = requestedAt)
        assertEquals(ListenerConnection.CONNECTING, ListenerHealthPolicy.assess(rebinding, requestedAt + 5_000L))
        assertEquals(
            ListenerConnection.DISCONNECTED,
            ListenerHealthPolicy.assess(rebinding, requestedAt + ListenerHealthPolicy.REBIND_GRACE_MILLIS)
        )
    }

    @Test
    fun neverConnectedListenerWarnsImmediately() {
        val fresh = ListenerHealthState(processStartedAt = processStart)
        assertEquals(ListenerConnection.DISCONNECTED, ListenerHealthPolicy.assess(fresh, processStart + 1_000L))
    }

    @Test
    fun autoRebindOnlyWhenGrantedDisconnectedAndNotAlreadyPending() {
        val now = processStart + 1_000L
        assertTrue(ListenerHealthPolicy.shouldAutoRebind(restartedAfterConnect, permissionGranted = true, now = now))
        assertFalse(ListenerHealthPolicy.shouldAutoRebind(restartedAfterConnect, permissionGranted = false, now = now))
        assertFalse(
            ListenerHealthPolicy.shouldAutoRebind(
                restartedAfterConnect.copy(connected = true),
                permissionGranted = true,
                now = now
            )
        )
        assertFalse(
            ListenerHealthPolicy.shouldAutoRebind(
                restartedAfterConnect.copy(lastRebindRequestedAt = now - 1_000L),
                permissionGranted = true,
                now = now
            )
        )
    }

    private fun inputs(connection: ListenerConnection) = StatusInputs(
        listenerPermission = true,
        listenerConnection = connection,
        canPostNotifications = true,
        ignoringBatteryOptimizations = true,
        keepAliveEnabled = true,
        forwardingEnabled = true,
        forwardTargetsConfigured = true,
        smsPermissionGranted = true,
        queue = ForwardQueueCounts(),
        acknowledged = StatusCheck.entries.filter { it.acknowledgeable }.map { it.name }.toSet()
    )
}
