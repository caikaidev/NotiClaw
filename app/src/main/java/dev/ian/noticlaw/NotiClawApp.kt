package dev.ian.noticlaw

import android.app.Application
import dev.ian.noticlaw.data.local.NotiClawDatabase
import dev.ian.noticlaw.data.remote.LlmClient
import dev.ian.noticlaw.data.settings.SettingsRepository

import dev.ian.noticlaw.utils.FileLoggingTree
import timber.log.Timber

class NotiClawApp : Application() {

    lateinit var database: NotiClawDatabase
        private set
    lateinit var settingsRepository: SettingsRepository
        private set
    lateinit var llmClient: LlmClient
        private set

    override fun onCreate() {
        super.onCreate()
        
        Timber.plant(Timber.DebugTree())
        Timber.plant(FileLoggingTree(this))
        Timber.i("NotiClaw Application Started")
        
        database = NotiClawDatabase.getInstance(this)
        settingsRepository = SettingsRepository.getInstance(this)
        llmClient = LlmClient.getInstance()
    }
}
