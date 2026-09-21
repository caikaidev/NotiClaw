package dev.ian.noticlaw.domain.rules

import android.content.Context
import androidx.core.content.edit
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class RuleConfiguration(
    val monitoredPackages: Set<String>,
    val semanticRules: Map<String, String>
)

class RuleRepository(
    context: Context
) : RuleProvider {
    private val preferences =
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val _configuration = MutableStateFlow(loadConfiguration())
    val configuration: StateFlow<RuleConfiguration> = _configuration.asStateFlow()

    override suspend fun rulesFor(notification: NormalizedNotification): AnalysisRules {
        val current = _configuration.value
        val monitored = notification.packageName in current.monitoredPackages
        val semanticRule = current.semanticRules[notification.packageName]
        return AnalysisRules(
            analysisEnabled = monitored,
            semanticRules = semanticRule?.takeIf(String::isNotBlank)?.let(::listOf).orEmpty()
        )
    }

    fun isMonitored(packageName: String): Boolean =
        packageName in _configuration.value.monitoredPackages

    fun setMonitored(packageName: String, monitored: Boolean, maximumApps: Int): Boolean {
        val updated = _configuration.value.monitoredPackages.toMutableSet()
        if (monitored && packageName !in updated && updated.size >= maximumApps) {
            return false
        }
        if (monitored) {
            updated.add(packageName)
        } else {
            updated.remove(packageName)
        }
        preferences.edit { putStringSet(KEY_MONITORED_PACKAGES, updated) }
        _configuration.value = loadConfiguration()
        return true
    }

    fun saveSemanticRule(packageName: String, rule: String) {
        preferences.edit {
            if (rule.isBlank()) {
                remove(ruleKey(packageName))
            } else {
                putString(ruleKey(packageName), rule.trim())
            }
        }
        _configuration.value = loadConfiguration()
    }

    private fun loadConfiguration(): RuleConfiguration {
        val monitored = preferences.getStringSet(KEY_MONITORED_PACKAGES, emptySet())
            ?.toSet()
            .orEmpty()
        val rules = monitored.mapNotNull { packageName ->
            preferences.getString(ruleKey(packageName), null)?.let { packageName to it }
        }.toMap()
        return RuleConfiguration(monitored, rules)
    }

    private fun ruleKey(packageName: String): String = "rule.$packageName"

    private companion object {
        const val PREFERENCES_NAME = "notification_rules"
        const val KEY_MONITORED_PACKAGES = "monitored_packages"
    }
}
