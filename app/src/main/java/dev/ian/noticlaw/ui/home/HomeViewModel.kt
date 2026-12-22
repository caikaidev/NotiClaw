package dev.ian.noticlaw.ui.home

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import dev.ian.noticlaw.NotiClawApp
import dev.ian.noticlaw.ai.local.LocalModelInfo
import dev.ian.noticlaw.ai.remote.RemoteAiConfig
import dev.ian.noticlaw.data.local.AuditLogEntity
import dev.ian.noticlaw.forward.ForwardConfig
import dev.ian.noticlaw.forward.ForwardQueueCounts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class HomeViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as NotiClawApp
    private val db = app.database

    val totalCount: Flow<Int> = db.auditLogDao().count()
    val noiseCount: Flow<Int> = db.auditLogDao().noiseCount()
    val corpusCount: Flow<Int> = app.corpusRepository.observeActiveCount()
    val messageSampleCount: Flow<Int> = app.messageSampleRepository.observeCount()
    val monitoredCount: Flow<Int> =
        app.ruleRepository.configuration.map { it.monitoredPackages.size }
    val forwardConfig: StateFlow<ForwardConfig> = app.forwardConfigStore.config
    val forwardQueueCounts: Flow<ForwardQueueCounts> = app.forwardQueueCounts
    val recentLogs: Flow<List<AuditLogEntity>> =
        db.auditLogDao().observeAll().map { it.take(RECENT_LOGS_LIMIT) }
    val remoteAiConfig: StateFlow<RemoteAiConfig> = app.remoteAiConfigStore.config

    suspend fun loadActiveLocalModel(): LocalModelInfo? = withContext(Dispatchers.IO) {
        app.modelManager.activeModel()
    }

    private companion object {
        const val RECENT_LOGS_LIMIT = 3
    }
}
