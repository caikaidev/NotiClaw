package dev.ian.noticlaw.privacy

enum class DataEgressTarget {
    LOCAL_DATABASE,
    LOCAL_MODEL,
    BROWSER,
    SHARE_INTENT,
    EXPORTED_SERVICE,
    NETWORK,
    FORWARD
}

data class DataEgressRequest(
    val target: DataEgressTarget,
    val containsNotificationContent: Boolean,
    val userInitiated: Boolean
)

class DataEgressPolicy(
    private val remoteNetworkAllowed: Boolean = false,
    private val forwardAllowed: Boolean = false
) {
    fun isAllowed(request: DataEgressRequest): Boolean = when (request.target) {
        DataEgressTarget.LOCAL_DATABASE,
        DataEgressTarget.LOCAL_MODEL -> true
        DataEgressTarget.BROWSER,
        DataEgressTarget.SHARE_INTENT,
        DataEgressTarget.EXPORTED_SERVICE ->
            !request.containsNotificationContent && request.userInitiated
        DataEgressTarget.NETWORK -> remoteNetworkAllowed
        // A test push carries no notification content, so it may precede opt-in.
        DataEgressTarget.FORWARD -> forwardAllowed || !request.containsNotificationContent
    }
}
