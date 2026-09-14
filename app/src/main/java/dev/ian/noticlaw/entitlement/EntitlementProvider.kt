package dev.ian.noticlaw.entitlement

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

data class FeatureEntitlement(
    val isPro: Boolean,
    val maxMonitoredApps: Int,
    val maxRulesPerApp: Int,
    val profilesEnabled: Boolean,
    val advancedActionsEnabled: Boolean,
    val customModelsEnabled: Boolean,
    val pluginsEnabled: Boolean,
    val auditRetentionDays: Int?
)

interface EntitlementProvider {
    val entitlement: Flow<FeatureEntitlement>
}

class FreeEntitlementProvider : EntitlementProvider {
    override val entitlement: Flow<FeatureEntitlement> = flowOf(
        FeatureEntitlement(
            isPro = false,
            maxMonitoredApps = 3,
            maxRulesPerApp = 1,
            profilesEnabled = false,
            advancedActionsEnabled = false,
            customModelsEnabled = false,
            pluginsEnabled = false,
            auditRetentionDays = 7
        )
    )
}
