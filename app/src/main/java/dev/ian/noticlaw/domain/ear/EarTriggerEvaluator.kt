package dev.ian.noticlaw.domain.ear

enum class EarSkipReason {
    DISABLED,
    NO_ELIGIBLE_HEADPHONE,
    UNTRUSTED_BLUETOOTH_ONLY,
    ROUTE_NOT_HEADPHONE,
    SCREEN_ON,
    ACTIVE_CALL,
    ACTIVE_NAVIGATION,
    ACTIVE_MEDIA,
    AUDIO_STATE_UNVERIFIABLE
}

sealed interface EarTriggerDecision {
    data object Allow : EarTriggerDecision
    data class Skip(val reason: EarSkipReason) : EarTriggerDecision
}

/**
 * Pure policy gate deciding whether an automatic ear briefing is allowed right now.
 *
 * Enforces:
 * - Wired headphones or explicitly trusted Bluetooth headphones only (never speakers/cars).
 * - Screen off / locked when configured.
 * - Never preempts active audio, video, calls, or navigation; fails closed if playback
 *   state cannot be reliably verified.
 */
object EarTriggerEvaluator {

    fun evaluate(
        config: EarBriefingConfig,
        headphoneState: HeadphoneConnectionState,
        isLockedOrScreenOff: Boolean,
        audioEnvironment: AudioEnvironmentStatus
    ): EarTriggerDecision {
        if (!config.enabled) {
            return EarTriggerDecision.Skip(EarSkipReason.DISABLED)
        }
        if (config.onlyWhenLockedOrScreenOff && !isLockedOrScreenOff) {
            return EarTriggerDecision.Skip(EarSkipReason.SCREEN_ON)
        }
        when (audioEnvironment) {
            AudioEnvironmentStatus.IDLE -> Unit
            AudioEnvironmentStatus.ACTIVE_CALL ->
                return EarTriggerDecision.Skip(EarSkipReason.ACTIVE_CALL)
            AudioEnvironmentStatus.ACTIVE_NAVIGATION ->
                return EarTriggerDecision.Skip(EarSkipReason.ACTIVE_NAVIGATION)
            AudioEnvironmentStatus.ACTIVE_MEDIA ->
                return EarTriggerDecision.Skip(EarSkipReason.ACTIVE_MEDIA)
            AudioEnvironmentStatus.UNVERIFIABLE ->
                return EarTriggerDecision.Skip(EarSkipReason.AUDIO_STATE_UNVERIFIABLE)
        }
        if (headphoneState.routedToSpeaker || !headphoneState.routeVerified) {
            return EarTriggerDecision.Skip(EarSkipReason.ROUTE_NOT_HEADPHONE)
        }
        if (!headphoneState.hasEligibleOutput(config.trustedBluetoothDevices)) {
            val hasUntrustedBt = headphoneState.connectedDevices.any {
                it.kind == HeadphoneKind.BLUETOOTH
            }
            return EarTriggerDecision.Skip(
                if (hasUntrustedBt) {
                    EarSkipReason.UNTRUSTED_BLUETOOTH_ONLY
                } else {
                    EarSkipReason.NO_ELIGIBLE_HEADPHONE
                }
            )
        }
        return EarTriggerDecision.Allow
    }
}
