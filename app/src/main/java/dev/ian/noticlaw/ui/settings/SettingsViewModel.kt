package dev.ian.noticlaw.ui.settings

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.ian.noticlaw.NotiClawApp
import dev.ian.noticlaw.data.remote.LlmClient
import dev.ian.noticlaw.data.settings.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SettingsViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as NotiClawApp
    private val repo: SettingsRepository = app.settingsRepository
    private val llmClient: LlmClient = app.llmClient

    val apiKey: StateFlow<String> = repo.apiKey.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), ""
    )
    val baseUrl: StateFlow<String> = repo.baseUrl.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), "https://api.openai.com/"
    )
    val model: StateFlow<String> = repo.model.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), "gpt-4o-mini"
    )

    // ── Self-Test state ──────────────────────────────────────
    sealed class TestState {
        data object Idle : TestState()
        data object Loading : TestState()
        data class Success(val reply: String) : TestState()
        data class Error(val message: String) : TestState()
    }

    private val _testState = MutableStateFlow<TestState>(TestState.Idle)
    val testState: StateFlow<TestState> = _testState.asStateFlow()

    fun saveSettings(apiKey: String, baseUrl: String, model: String) {
        viewModelScope.launch {
            repo.saveApiKey(apiKey)
            repo.saveBaseUrl(baseUrl)
            repo.saveModel(model)
        }
    }

    fun runSelfTest(apiKey: String, baseUrl: String, model: String) {
        viewModelScope.launch {
            _testState.value = TestState.Loading
            val result = llmClient.testConnection(
                baseUrl = baseUrl,
                apiKey = apiKey,
                model = model
            )
            _testState.value = result.fold(
                onSuccess = { TestState.Success(it) },
                onFailure = { TestState.Error(it.message ?: "Unknown error") }
            )
        }
    }
}
