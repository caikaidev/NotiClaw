package dev.ian.noticlaw.ui.home

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import dev.ian.noticlaw.NotiClawApp
import kotlinx.coroutines.flow.Flow

class HomeViewModel(application: Application) : AndroidViewModel(application) {

    private val db = (application as NotiClawApp).database

    val totalCount: Flow<Int> = db.auditLogDao().count()
    val noiseCount: Flow<Int> = db.auditLogDao().noiseCount()
}
