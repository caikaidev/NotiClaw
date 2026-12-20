package dev.ian.noticlaw.corpus

import android.content.Context
import androidx.core.content.edit
import dev.ian.noticlaw.domain.corpus.CorpusCollectionScope
import dev.ian.noticlaw.domain.corpus.CorpusExtractionOptions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class CorpusConfig(
    val collectionEnabled: Boolean = true,
    val scope: CorpusCollectionScope = CorpusCollectionScope.ALL_APPS,
    val redactSensitiveData: Boolean = true,
    val skipVerificationCodes: Boolean = true,
    val stripEmoji: Boolean = true,
    val autoApproveHighQuality: Boolean = true,
    val anonymizeSourceOnExport: Boolean = true,
    val minCjkChars: Int = 4,
    /** Keeps labeled notification / SMS samples locally for JSON / CSV export. */
    val messageSamplesEnabled: Boolean = true,
    val exportMaskPhoneNumbers: Boolean = true,
    val exportMaskVerificationCodes: Boolean = true,
    val exportMaskAmounts: Boolean = true
) {
    fun toExtractionOptions(): CorpusExtractionOptions = CorpusExtractionOptions(
        minCjkChars = minCjkChars.coerceIn(2, 20),
        redactSensitiveData = redactSensitiveData,
        skipVerificationCodes = skipVerificationCodes,
        stripEmoji = stripEmoji
    )
}

class CorpusConfigStore(context: Context) {
    private val preferences =
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(load())
    val config: StateFlow<CorpusConfig> = _config.asStateFlow()

    fun update(transform: (CorpusConfig) -> CorpusConfig) {
        val updated = transform(_config.value)
        preferences.edit {
            putBoolean(KEY_ENABLED, updated.collectionEnabled)
            putString(KEY_SCOPE, updated.scope.name)
            putBoolean(KEY_REDACT_SENSITIVE, updated.redactSensitiveData)
            putBoolean(KEY_SKIP_OTP, updated.skipVerificationCodes)
            putBoolean(KEY_STRIP_EMOJI, updated.stripEmoji)
            putBoolean(KEY_AUTO_APPROVE, updated.autoApproveHighQuality)
            putBoolean(KEY_ANONYMIZE_SOURCE, updated.anonymizeSourceOnExport)
            putInt(KEY_MIN_CJK, updated.minCjkChars)
            putBoolean(KEY_MESSAGE_SAMPLES, updated.messageSamplesEnabled)
            putBoolean(KEY_MASK_PHONES, updated.exportMaskPhoneNumbers)
            putBoolean(KEY_MASK_CODES, updated.exportMaskVerificationCodes)
            putBoolean(KEY_MASK_AMOUNTS, updated.exportMaskAmounts)
        }
        _config.value = updated
    }

    private fun load(): CorpusConfig {
        val scopeName = preferences.getString(KEY_SCOPE, CorpusCollectionScope.ALL_APPS.name)
        val scope = CorpusCollectionScope.entries.firstOrNull { it.name == scopeName }
            ?: CorpusCollectionScope.ALL_APPS
        return CorpusConfig(
            collectionEnabled = preferences.getBoolean(KEY_ENABLED, true),
            scope = scope,
            redactSensitiveData = preferences.getBoolean(KEY_REDACT_SENSITIVE, true),
            skipVerificationCodes = preferences.getBoolean(KEY_SKIP_OTP, true),
            stripEmoji = preferences.getBoolean(KEY_STRIP_EMOJI, true),
            autoApproveHighQuality = preferences.getBoolean(KEY_AUTO_APPROVE, true),
            anonymizeSourceOnExport = preferences.getBoolean(KEY_ANONYMIZE_SOURCE, true),
            minCjkChars = preferences.getInt(KEY_MIN_CJK, 4).coerceIn(2, 20),
            messageSamplesEnabled = preferences.getBoolean(KEY_MESSAGE_SAMPLES, true),
            exportMaskPhoneNumbers = preferences.getBoolean(KEY_MASK_PHONES, true),
            exportMaskVerificationCodes = preferences.getBoolean(KEY_MASK_CODES, true),
            exportMaskAmounts = preferences.getBoolean(KEY_MASK_AMOUNTS, true)
        )
    }

    private companion object {
        const val PREFERENCES_NAME = "chinese_corpus_config"
        const val KEY_ENABLED = "collection_enabled"
        const val KEY_SCOPE = "collection_scope"
        const val KEY_REDACT_SENSITIVE = "redact_sensitive_data"
        const val KEY_SKIP_OTP = "skip_verification_codes"
        const val KEY_STRIP_EMOJI = "strip_emoji"
        const val KEY_AUTO_APPROVE = "auto_approve_high_quality"
        const val KEY_ANONYMIZE_SOURCE = "anonymize_source_on_export"
        const val KEY_MIN_CJK = "min_cjk_chars"
        const val KEY_MESSAGE_SAMPLES = "message_samples_enabled"
        const val KEY_MASK_PHONES = "export_mask_phone_numbers"
        const val KEY_MASK_CODES = "export_mask_verification_codes"
        const val KEY_MASK_AMOUNTS = "export_mask_amounts"
    }
}
