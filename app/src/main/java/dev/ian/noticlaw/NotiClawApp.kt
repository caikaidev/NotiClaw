package dev.ian.noticlaw

import android.app.Application
import dev.ian.noticlaw.data.local.NotiClawDatabase
import dev.ian.noticlaw.data.remote.LlmClient
import dev.ian.noticlaw.data.settings.SettingsRepository

class NotiClawApp : Application() {

    lateinit var database: NotiClawDatabase
        private set
    lateinit var settingsRepository: SettingsRepository
        private set
    lateinit var llmClient: LlmClient
        private set

    override fun onCreate() {
        super.onCreate()
        database = NotiClawDatabase.getInstance(this)
        settingsRepository = SettingsRepository.getInstance(this)
        llmClient = LlmClient.getInstance()
    }
}
