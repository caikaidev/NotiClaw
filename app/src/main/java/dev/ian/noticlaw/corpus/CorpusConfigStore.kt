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
    val minCjkChars: Int = 4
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
            minCjkChars = preferences.getInt(KEY_MIN_CJK, 4).coerceIn(2, 20)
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
    }
}
