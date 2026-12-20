package dev.ian.noticlaw.ui.home

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import dev.ian.noticlaw.NotiClawApp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class HomeViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as NotiClawApp
    private val db = app.database

    val totalCount: Flow<Int> = db.auditLogDao().count()
    val noiseCount: Flow<Int> = db.auditLogDao().noiseCount()
    val corpusCount: Flow<Int> = app.corpusRepository.observeActiveCount()
    val messageSampleCount: Flow<Int> = app.messageSampleRepository.observeCount()
    val monitoredCount: Flow<Int> =
        app.ruleRepository.configuration.map { it.monitoredPackages.size }
}
