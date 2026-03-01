package dev.ian.noticlaw.ui.auditlog

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import dev.ian.noticlaw.NotiClawApp
import dev.ian.noticlaw.data.local.AuditLogEntity
import kotlinx.coroutines.flow.Flow

class AuditLogViewModel(application: Application) : AndroidViewModel(application) {

    private val dao = (application as NotiClawApp).database.auditLogDao()

    val logs: Flow<List<AuditLogEntity>> = dao.observeAll()
}
