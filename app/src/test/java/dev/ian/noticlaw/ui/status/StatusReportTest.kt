package dev.ian.noticlaw.ui.status

import dev.ian.noticlaw.forward.ForwardQueueCounts
import dev.ian.noticlaw.service.ListenerConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusReportTest {
    private val healthy = StatusInputs(
        listenerPermission = true,
        listenerConnection = ListenerConnection.CONNECTED,
        canPostNotifications = true,
        ignoringBatteryOptimizations = true,
        keepAliveEnabled = true,
        forwardingEnabled = true,
        forwardTargetsConfigured = true,
        smsPermissionGranted = true,
        queue = ForwardQueueCounts(),
        acknowledged = StatusCheck.entries.filter { it.acknowledgeable }.map { it.name }.toSet()
    )

    @Test
    fun fullySetUpDeviceHasNoIssues() {
        val entries = StatusReport.build(healthy)
        assertEquals(0, StatusReport.issueCount(entries))
        assertTrue(entries.all { it.level == StatusLevel.OK })
    }

    @Test
    fun missingNotificationAccessIsAnErrorListedFirst() {
        val entries = StatusReport.build(healthy.copy(listenerPermission = false))
        assertEquals(StatusEntry(StatusCheck.NOTIFICATION_ACCESS, StatusLevel.ERROR), entries.first())
        assertTrue(StatusReport.hasError(entries))
        assertFalse("connection is meaningless without the permission", entries.any { it.check == StatusCheck.LISTENER_CONNECTED })
    }

    @Test
    fun unconfirmedOemSettingsCountAsIssues() {
        val entries = StatusReport.build(healthy.copy(acknowledged = emptySet()))
        assertEquals(4, StatusReport.issueCount(entries))
        assertTrue(entries.filter { it.check.acknowledgeable }.all { it.level == StatusLevel.MANUAL })
    }

    @Test
    fun forwardingChecksOnlyAppearWhenForwardingIsOn() {
        val entries = StatusReport.build(healthy.copy(forwardingEnabled = false, keepAliveEnabled = false))
        val checks = entries.map { it.check }
        assertFalse(StatusCheck.FORWARD_QUEUE in checks)
        assertFalse(StatusCheck.OEM_SMS_CODE_PROTECTION in checks)
        assertEquals(StatusLevel.OPTIONAL, entries.first { it.check == StatusCheck.KEEP_ALIVE }.level)
    }

    @Test
    fun failedForwardsAndMissingKeepAliveNeedAttention() {
        val entries = StatusReport.build(
            healthy.copy(keepAliveEnabled = false, queue = ForwardQueueCounts(failed = 2))
        )
        assertEquals(StatusLevel.WARNING, entries.first { it.check == StatusCheck.KEEP_ALIVE }.level)
        assertEquals(StatusLevel.WARNING, entries.first { it.check == StatusCheck.FORWARD_QUEUE }.level)
        assertEquals(2, StatusReport.issueCount(entries))
    }
}
