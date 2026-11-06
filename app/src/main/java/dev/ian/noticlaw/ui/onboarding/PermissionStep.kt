package dev.ian.noticlaw.ui.onboarding

/**
 * Settings that let NotiClaw work and stay alive in the background.
 *
 * [detectable] steps have a status the app can read back from the system; the rest
 * live in OEM or per-channel screens with no public query API, so the user confirms
 * them by hand.
 */
enum class PermissionStep(val required: Boolean, val detectable: Boolean) {
    NOTIFICATION_ACCESS(required = true, detectable = true),
    POST_NOTIFICATIONS(required = false, detectable = true),
    BATTERY_OPTIMIZATION(required = false, detectable = true),
    BACKGROUND_START(required = false, detectable = false),
    LOCK_SCREEN(required = false, detectable = false)
}

object PermissionGuide {
    private const val TIRAMISU = 33

    fun applicableSteps(sdkInt: Int): List<PermissionStep> =
        PermissionStep.entries.filter { it != PermissionStep.POST_NOTIFICATIONS || sdkInt >= TIRAMISU }

    fun isSatisfied(
        step: PermissionStep,
        granted: Set<PermissionStep>,
        acknowledged: Set<PermissionStep>
    ): Boolean = if (step.detectable) step in granted else step in acknowledged

    /** Index of the first unsatisfied step after [fromIndex], or `steps.size` when none remain. */
    fun nextPendingIndex(
        steps: List<PermissionStep>,
        fromIndex: Int,
        granted: Set<PermissionStep>,
        acknowledged: Set<PermissionStep>
    ): Int {
        for (i in (fromIndex + 1) until steps.size) {
            if (!isSatisfied(steps[i], granted, acknowledged)) return i
        }
        return steps.size
    }

    fun satisfiedCount(
        steps: List<PermissionStep>,
        granted: Set<PermissionStep>,
        acknowledged: Set<PermissionStep>
    ): Int = steps.count { isSatisfied(it, granted, acknowledged) }

    fun missingRequired(
        steps: List<PermissionStep>,
        granted: Set<PermissionStep>,
        acknowledged: Set<PermissionStep>
    ): Boolean = steps.any { it.required && !isSatisfied(it, granted, acknowledged) }
}
