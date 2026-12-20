package dev.ian.noticlaw.ui.messages

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.ian.noticlaw.NotiClawApp
import dev.ian.noticlaw.corpus.CorpusConfig
import dev.ian.noticlaw.domain.message.MessageExportFormat
import dev.ian.noticlaw.domain.message.MessageLabel
import dev.ian.noticlaw.domain.message.RedactionOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import timber.log.Timber

sealed interface MessageExportState {
    data object Idle : MessageExportState
    data object Running : MessageExportState
    data class Done(val count: Int) : MessageExportState
    data class Cleared(val count: Int) : MessageExportState
    data class Failed(val reason: String) : MessageExportState
}

class MessageSamplesViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as NotiClawApp
    private val repository = app.messageSampleRepository
    private val _exportState = MutableStateFlow<MessageExportState>(MessageExportState.Idle)

    val config: StateFlow<CorpusConfig> = app.corpusConfigStore.config
    val count: Flow<Int> = repository.observeCount()
    val labelCounts: Flow<Map<MessageLabel, Int>> = repository.observeLabelCounts()
    val exportState: StateFlow<MessageExportState> = _exportState.asStateFlow()

    fun setCollectionEnabled(enabled: Boolean) =
        app.corpusConfigStore.update { it.copy(messageSamplesEnabled = enabled) }

    fun setMaskPhones(enabled: Boolean) =
        app.corpusConfigStore.update { it.copy(exportMaskPhoneNumbers = enabled) }

    fun setMaskCodes(enabled: Boolean) =
        app.corpusConfigStore.update { it.copy(exportMaskVerificationCodes = enabled) }

    fun setMaskAmounts(enabled: Boolean) =
        app.corpusConfigStore.update { it.copy(exportMaskAmounts = enabled) }

    fun suggestedFileName(format: MessageExportFormat): String = repository.suggestedFileName(format)

    fun export(destination: Uri, format: MessageExportFormat) {
        val current = config.value
        val options = RedactionOptions(
            maskPhoneNumbers = current.exportMaskPhoneNumbers,
            maskVerificationCodes = current.exportMaskVerificationCodes,
            maskAmounts = current.exportMaskAmounts
        )
        viewModelScope.launch {
            _exportState.value = MessageExportState.Running
            _exportState.value = try {
                MessageExportState.Done(repository.export(destination, format, options))
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                Timber.w(failure, "event=message_samples_export_failed")
                MessageExportState.Failed(failure.message ?: failure.javaClass.simpleName)
            }
        }
    }

    fun clear() {
        viewModelScope.launch {
            _exportState.value = MessageExportState.Cleared(repository.clear())
        }
    }
}
