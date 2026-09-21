package dev.ian.noticlaw.privacy

enum class DataEgressTarget {
    LOCAL_DATABASE,
    LOCAL_MODEL,
    BROWSER,
    SHARE_INTENT,
    EXPORTED_SERVICE,
    NETWORK
}

data class DataEgressRequest(
    val target: DataEgressTarget,
    val containsNotificationContent: Boolean,
    val userInitiated: Boolean
)

class DataEgressPolicy(
    private val remoteNetworkAllowed: Boolean = false
) {
    fun isAllowed(request: DataEgressRequest): Boolean = when (request.target) {
        DataEgressTarget.LOCAL_DATABASE,
        DataEgressTarget.LOCAL_MODEL -> true
        DataEgressTarget.BROWSER,
        DataEgressTarget.SHARE_INTENT,
        DataEgressTarget.EXPORTED_SERVICE -> request.userInitiated
        DataEgressTarget.NETWORK -> remoteNetworkAllowed
    }
}
