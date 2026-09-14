package dev.ian.noticlaw.ui.settings

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.ian.noticlaw.NotiClawApp
import dev.ian.noticlaw.data.local.PackageStat
import dev.ian.noticlaw.domain.rules.RuleConfiguration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Locale

data class AppRuleUiState(
    val packageName: String,
    val appName: String,
    val capturedCount: Int,
    val monitored: Boolean,
    val semanticRule: String
)

data class RuleSettingsUiState(
    val apps: List<AppRuleUiState> = emptyList(),
    val availableApps: List<AppRuleUiState> = emptyList(),
    val monitoredCount: Int = 0,
    val maximumApps: Int = 3,
    val isAppListLoading: Boolean = false
)

private data class AppCatalogState(
    val apps: List<LaunchableApp> = emptyList(),
    val loading: Boolean = false
)

class SettingsViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as NotiClawApp
    private val repository = app.ruleRepository
    private val launcherAppRepository = LauncherAppRepository(
        packageManager = application.packageManager,
        ownPackageName = application.packageName
    )
    private val appCatalog = MutableStateFlow(AppCatalogState())

    val ruleSettings: StateFlow<RuleSettingsUiState> = combine(
        app.database.rawNotificationDao().getPackageStats(),
        repository.configuration,
        app.entitlementProvider.entitlement,
        appCatalog
    ) { packages, configuration, entitlement, catalog ->
        val availableApps = buildAppRuleStates(
            launchableApps = catalog.apps,
            capturedPackages = packages,
            configuration = configuration
        )
        RuleSettingsUiState(
            apps = availableApps.filter { it.monitored || it.capturedCount > 0 },
            availableApps = availableApps,
            monitoredCount = configuration.monitoredPackages.size,
            maximumApps = entitlement.maxMonitoredApps,
            isAppListLoading = catalog.loading
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = RuleSettingsUiState()
    )

    fun setMonitored(packageName: String, monitored: Boolean): Boolean =
        repository.setMonitored(
            packageName = packageName,
            monitored = monitored,
            maximumApps = ruleSettings.value.maximumApps
        )

    fun saveRule(packageName: String, rule: String) {
        repository.saveSemanticRule(packageName, rule)
    }

    fun loadLaunchableApps() {
        if (appCatalog.value.loading) {
            return
        }
        appCatalog.value = appCatalog.value.copy(loading = true)
        viewModelScope.launch(Dispatchers.IO) {
            val apps = runCatching { launcherAppRepository.loadApps() }
                .getOrDefault(emptyList())
            appCatalog.value = AppCatalogState(
                apps = apps,
                loading = false
            )
        }
    }
}

internal fun buildAppRuleStates(
    launchableApps: List<LaunchableApp>,
    capturedPackages: List<PackageStat>,
    configuration: RuleConfiguration
): List<AppRuleUiState> {
    val launchableByPackage = launchableApps.associateBy(LaunchableApp::packageName)
    val capturedByPackage = capturedPackages.associateBy(PackageStat::packageName)
    val packageNames = buildSet {
        addAll(launchableByPackage.keys)
        addAll(capturedByPackage.keys)
        addAll(configuration.monitoredPackages)
    }

    return packageNames.map { packageName ->
        AppRuleUiState(
            packageName = packageName,
            appName = launchableByPackage[packageName]?.label ?: packageName,
            capturedCount = capturedByPackage[packageName]?.count ?: 0,
            monitored = packageName in configuration.monitoredPackages,
            semanticRule = configuration.semanticRules[packageName].orEmpty()
        )
    }.sortedWith(
        compareByDescending<AppRuleUiState> { it.monitored }
            .thenByDescending { it.capturedCount > 0 }
            .thenBy { it.appName.lowercase(Locale.ROOT) }
            .thenBy(AppRuleUiState::packageName)
    )
}
