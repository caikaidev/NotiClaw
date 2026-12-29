package dev.ian.noticlaw.ui.auditlog

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.ian.noticlaw.NotiClawApp
import dev.ian.noticlaw.data.local.AuditLogEntity
import dev.ian.noticlaw.diagnostics.SupportBundleExporter
import dev.ian.noticlaw.diagnostics.SupportBundleSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AuditLogViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as NotiClawApp
    private val dao = app.database.auditLogDao()
    private val exporter = SupportBundleExporter(
        context = app,
        database = app.database,
        ruleRepository = app.ruleRepository,
        modelManager = app.modelManager,
        modelEngine = app.localModelEngine,
        earConfigSummary = {
            val ear = app.earConfigStore.config.value
            val cf = app.cloudflareRelayConfigStore.config.value
            val budget = app.earLearningBudgetStore.state.value
            mapOf(
                "enabled" to ear.enabled.toString(),
                "sinkPluginActive" to app.isEarBriefingActive.toString(),
                "learningModeEnabled" to ear.learningModeEnabled.toString(),
                "normalRepeatCount" to ear.normalRepeatCount.toString(),
                "slowRepeatCount" to ear.slowRepeatCount.toString(),
                "slowSpeechRate" to ear.slowSpeechRate.toString(),
                "repeatKeyPhrases" to ear.repeatKeyPhrases.toString(),
                "dailyQuotaLimit" to ear.dailyQuotaLimit.toString(),
                "spokenToday" to budget.spokenCountToday.toString(),
                "templateFamiliarityDecay" to ear.templateFamiliarityDecayEnabled.toString(),
                "cfRelayEnabled" to cf.enabled.toString(),
                "cfRelayConfigured" to cf.isUsable.toString(),
                "allowCloudPrivateChats" to ear.allowCloudPrivateChats.toString(),
                "briefScope" to ear.briefScope.name,
                "filterGroupChats" to ear.filterGroupChats.toString(),
                "announceHiddenContent" to ear.announceHiddenContent.toString(),
                "onlyHighPriority" to ear.onlyHighPriority.toString(),
                "onlyWhenLockedOrScreenOff" to ear.onlyWhenLockedOrScreenOff.toString(),
                "playbackMode" to ear.playbackMode.name,
                "ttsEngine" to ear.ttsEngine.name,
                "trustedBluetoothCount" to ear.trustedBluetoothDevices.size.toString()
            )
        }
    )
    private val _exportState = MutableStateFlow<SupportBundleExportState>(
        SupportBundleExportState.Idle
    )

    val exportState: StateFlow<SupportBundleExportState> = _exportState.asStateFlow()
    val logs: Flow<List<AuditLogEntity>> = dao.observeAll()

    fun suggestedBundleName(): String {
        val timestamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        return "noticlaw-support-$timestamp.zip"
    }

    fun exportSupportBundle(destination: Uri) {
        if (_exportState.value is SupportBundleExportState.Exporting) {
            return
        }
        viewModelScope.launch {
            _exportState.value = SupportBundleExportState.Exporting
            _exportState.value = runCatching {
                exporter.export(destination)
            }.fold(
                onSuccess = SupportBundleExportState::Success,
                onFailure = {
                    Timber.e(it, "event=support_bundle_export_failed")
                    SupportBundleExportState.Failure(
                        it.message ?: it.javaClass.simpleName
                    )
                }
            )
        }
    }

    fun consumeExportResult() {
        if (_exportState.value !is SupportBundleExportState.Exporting) {
            _exportState.value = SupportBundleExportState.Idle
        }
    }
}

sealed interface SupportBundleExportState {
    data object Idle : SupportBundleExportState
    data object Exporting : SupportBundleExportState
    data class Success(val summary: SupportBundleSummary) : SupportBundleExportState
    data class Failure(val reason: String) : SupportBundleExportState
}
