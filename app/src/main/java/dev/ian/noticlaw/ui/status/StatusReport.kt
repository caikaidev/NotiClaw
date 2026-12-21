package dev.ian.noticlaw.ui.status

import dev.ian.noticlaw.forward.ForwardQueueCounts
import dev.ian.noticlaw.service.ListenerConnection

enum class StatusLevel {
    OK,
    /** Not required; shown so the user knows the option exists. */
    OPTIONAL,

    /** Something the app cannot read back; the user confirms it by hand. */
    MANUAL,

    /** Being verified (e.g. the listener is rebinding); not counted as a problem. */
    CHECKING,
    WARNING,
    ERROR
}

enum class StatusCheck {
    NOTIFICATION_ACCESS,
    LISTENER_CONNECTED,
    POST_NOTIFICATIONS,
    BATTERY_OPTIMIZATION,
    KEEP_ALIVE,
    FORWARD_TARGETS,
    SMS_PERMISSION,
    FORWARD_QUEUE,
    OEM_AUTOSTART,
    OEM_BACKGROUND_POWER,
    OEM_LOCK_RECENTS,
    OEM_SMS_CODE_PROTECTION;

    val acknowledgeable: Boolean
        get() = name.startsWith("OEM_")
}

data class StatusInputs(
    val listenerPermission: Boolean,
    val listenerConnection: ListenerConnection,
    val canPostNotifications: Boolean,
    val ignoringBatteryOptimizations: Boolean,
    val keepAliveEnabled: Boolean,
    val forwardingEnabled: Boolean,
    val forwardTargetsConfigured: Boolean,
    val smsPermissionGranted: Boolean,
    val queue: ForwardQueueCounts,
    val acknowledged: Set<String>
)

data class StatusEntry(val check: StatusCheck, val level: StatusLevel)

/** Builds the ordered status list: problems that stop the app first, OEM settings last. */
object StatusReport {
    fun build(inputs: StatusInputs): List<StatusEntry> = buildList {
        add(entry(StatusCheck.NOTIFICATION_ACCESS, if (inputs.listenerPermission) StatusLevel.OK else StatusLevel.ERROR))
        if (inputs.listenerPermission) {
            add(
                entry(
                    StatusCheck.LISTENER_CONNECTED,
                    when (inputs.listenerConnection) {
                        ListenerConnection.CONNECTED -> StatusLevel.OK
                        ListenerConnection.CONNECTING -> StatusLevel.CHECKING
                        ListenerConnection.DISCONNECTED -> StatusLevel.WARNING
                    }
                )
            )
        }
        add(
            entry(
                StatusCheck.POST_NOTIFICATIONS,
                if (inputs.canPostNotifications) StatusLevel.OK else StatusLevel.WARNING
            )
        )
        add(
            entry(
                StatusCheck.BATTERY_OPTIMIZATION,
                if (inputs.ignoringBatteryOptimizations) StatusLevel.OK else StatusLevel.WARNING
            )
        )
        add(
            entry(
                StatusCheck.KEEP_ALIVE,
                when {
                    inputs.keepAliveEnabled -> StatusLevel.OK
                    inputs.forwardingEnabled -> StatusLevel.WARNING
                    else -> StatusLevel.OPTIONAL
                }
            )
        )
        if (inputs.forwardingEnabled) {
            add(
                entry(
                    StatusCheck.FORWARD_TARGETS,
                    if (inputs.forwardTargetsConfigured) StatusLevel.OK else StatusLevel.ERROR
                )
            )
            add(
                entry(
                    StatusCheck.SMS_PERMISSION,
                    if (inputs.smsPermissionGranted) StatusLevel.OK else StatusLevel.OPTIONAL
                )
            )
            add(
                entry(
                    StatusCheck.FORWARD_QUEUE,
                    if (inputs.queue.waiting == 0 && inputs.queue.failed == 0) StatusLevel.OK else StatusLevel.WARNING
                )
            )
        }
        add(manual(StatusCheck.OEM_AUTOSTART, inputs))
        add(manual(StatusCheck.OEM_BACKGROUND_POWER, inputs))
        add(manual(StatusCheck.OEM_LOCK_RECENTS, inputs))
        if (inputs.forwardingEnabled) add(manual(StatusCheck.OEM_SMS_CODE_PROTECTION, inputs))
    }.sortedByDescending { it.level.severity() }

    /** Items that need the user: errors, warnings, and unconfirmed manual settings. */
    fun issueCount(entries: List<StatusEntry>): Int =
        entries.count { it.level == StatusLevel.ERROR || it.level == StatusLevel.WARNING || it.level == StatusLevel.MANUAL }

    fun hasError(entries: List<StatusEntry>): Boolean = entries.any { it.level == StatusLevel.ERROR }

    private fun entry(check: StatusCheck, level: StatusLevel) = StatusEntry(check, level)

    private fun manual(check: StatusCheck, inputs: StatusInputs) =
        StatusEntry(check, if (check.name in inputs.acknowledged) StatusLevel.OK else StatusLevel.MANUAL)

    // Stable sort keeps the declared order within one severity.
    private fun StatusLevel.severity(): Int = when (this) {
        StatusLevel.ERROR -> 5
        StatusLevel.WARNING -> 4
        StatusLevel.MANUAL -> 3
        StatusLevel.CHECKING -> 2
        StatusLevel.OPTIONAL -> 1
        StatusLevel.OK -> 0
    }
}
