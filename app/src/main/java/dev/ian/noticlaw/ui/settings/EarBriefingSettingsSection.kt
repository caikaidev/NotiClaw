package dev.ian.noticlaw.ui.settings

import android.content.Intent
import android.net.Uri
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ian.noticlaw.R
import dev.ian.noticlaw.ai.remote.CloudflareRelayConfig
import dev.ian.noticlaw.corpus.EveningReviewExportFormat
import dev.ian.noticlaw.domain.ear.EarBriefScope
import dev.ian.noticlaw.domain.ear.EarBriefingConfig
import dev.ian.noticlaw.domain.ear.EarLearningBudgetState
import dev.ian.noticlaw.domain.ear.EarPlaybackMode
import dev.ian.noticlaw.domain.ear.EarTtsCatalog
import dev.ian.noticlaw.domain.ear.EarTtsEnginePreference
import dev.ian.noticlaw.domain.ear.HeadphoneConnectionState
import dev.ian.noticlaw.domain.ear.HeadphoneKind
import dev.ian.noticlaw.domain.ear.TtsModelTier
import dev.ian.noticlaw.ear.TtsDownloadFailureKind
import dev.ian.noticlaw.ear.TtsDownloadPhase
import dev.ian.noticlaw.ear.TtsEngineStatus
import dev.ian.noticlaw.ear.TtsPackInstallState
import dev.ian.noticlaw.ear.TtsQualityLevel
import dev.ian.noticlaw.ui.components.ExpandableSection
import dev.ian.noticlaw.ui.components.HintText
import dev.ian.noticlaw.ui.components.SectionCard
import dev.ian.noticlaw.ui.components.SwitchRow
import dev.ian.noticlaw.ui.components.Tag
import dev.ian.noticlaw.ui.onboarding.SystemSettings
import java.util.Locale
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EarBriefingSettingsSection(
    config: EarBriefingConfig,
    learningBudget: EarLearningBudgetState,
    todayLearnedCount: Int,
    cloudflareConfig: CloudflareRelayConfig,
    cloudflareTestState: CloudflareRelayTestState,
    eveningReviewExportState: EveningReviewExportState,
    headphoneState: HeadphoneConnectionState,
    ttsStatus: TtsEngineStatus,
    ttsPackStates: Map<TtsModelTier, TtsPackInstallState>,
    ttsTestState: EarTtsTestState,
    remoteAiActive: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onUpdateConfig: ((EarBriefingConfig) -> EarBriefingConfig) -> Unit,
    onResetTemplateFamiliarity: () -> Unit,
    onSaveCloudflareConfig: (CloudflareRelayConfig) -> Boolean,
    onTestCloudflareRelay: (CloudflareRelayConfig) -> Unit,
    onExportEveningReview: (Uri, EveningReviewExportFormat) -> Unit,
    suggestedEveningReviewFileName: (EveningReviewExportFormat) -> String,
    onTrustBluetoothDevice: (String) -> Unit,
    onRemoveTrustedBluetoothDevice: (String) -> Unit,
    onRefreshDevicesAndTts: () -> Unit,
    onTestTts: () -> Unit,
    onDownloadTtsPack: (TtsModelTier) -> Unit,
    onPauseTtsPack: (TtsModelTier) -> Unit,
    onCancelTtsPack: (TtsModelTier) -> Unit,
    onImportTtsPack: (TtsModelTier, Uri) -> Unit,
    onDeleteTtsPack: (TtsModelTier) -> Unit
) {
    val context = LocalContext.current
    var manualDeviceName by remember { mutableStateOf("") }
    var pendingImportTier by remember { mutableStateOf(TtsModelTier.LIGHTWEIGHT) }
    var cfEnabled by remember(cloudflareConfig) { mutableStateOf(cloudflareConfig.enabled) }
    var cfEndpoint by remember(cloudflareConfig) { mutableStateOf(cloudflareConfig.endpoint) }
    var cfModel by remember(cloudflareConfig) { mutableStateOf(cloudflareConfig.model) }
    var cfToken by remember(cloudflareConfig) { mutableStateOf(cloudflareConfig.relayToken) }
    var cfSavedFeedback by remember { mutableStateOf<Boolean?>(null) }

    val voicePackPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onImportTtsPack(pendingImportTier, uri)
        }
    }

    val reviewJsonExporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(EveningReviewExportFormat.REVIEW_JSON.mimeType)
    ) { uri ->
        if (uri != null) {
            onExportEveningReview(uri, EveningReviewExportFormat.REVIEW_JSON)
        }
    }

    val reviewMarkdownExporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(EveningReviewExportFormat.MARKDOWN.mimeType)
    ) { uri ->
        if (uri != null) {
            onExportEveningReview(uri, EveningReviewExportFormat.MARKDOWN)
        }
    }

    LaunchedEffect(Unit) {
        onRefreshDevicesAndTts()
    }

    val trustedBt = headphoneState.trustedBluetoothDevices(config.trustedBluetoothDevices)
    SectionCard {
        SwitchRow(
            title = stringResource(R.string.ear_briefing_enable),
            description = stringResource(R.string.ear_briefing_enable_desc),
            checked = config.enabled,
            onCheckedChange = onToggleEnabled,
            modifier = Modifier.testTag("ear_briefing_enable_switch")
        )
        if (trustedBt.isNotEmpty()) {
            HintText(
                text = stringResource(
                    R.string.ear_briefing_connected_trusted,
                    trustedBt.joinToString { it.name }
                )
            )
        }
        HintText(
            text = stringResource(R.string.ear_briefing_media_rule_hint),
            color = MaterialTheme.colorScheme.primary
        )
    }

    SectionCard(title = stringResource(R.string.ear_learning_section_title)) {
        SwitchRow(
            title = stringResource(R.string.ear_learning_mode_title),
            description = stringResource(R.string.ear_learning_mode_desc),
            checked = config.learningModeEnabled,
            onCheckedChange = { checked ->
                onUpdateConfig { it.copy(learningModeEnabled = checked) }
            },
            modifier = Modifier.testTag("ear_learning_mode_switch")
        )

        ExpandableSection(visible = config.learningModeEnabled) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                Text(
                    text = stringResource(R.string.ear_learning_normal_repeats_title),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                val normalRepeats = listOf(1, 2, 3)
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    normalRepeats.forEachIndexed { index, count ->
                        SegmentedButton(
                            selected = config.normalRepeatCount == count,
                            onClick = { onUpdateConfig { it.copy(normalRepeatCount = count) } },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = normalRepeats.size)
                        ) {
                            Text("${count}x")
                        }
                    }
                }

                Text(
                    text = stringResource(R.string.ear_learning_slow_repeats_title),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                val slowRepeats = listOf(0, 1, 2)
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    slowRepeats.forEachIndexed { index, count ->
                        SegmentedButton(
                            selected = config.slowRepeatCount == count,
                            onClick = { onUpdateConfig { it.copy(slowRepeatCount = count) } },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = slowRepeats.size)
                        ) {
                            Text("${count}x")
                        }
                    }
                }

                Text(
                    text = stringResource(R.string.ear_learning_slow_speed_title),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                val slowRates = listOf(0.70f to "0.70x", 0.78f to "0.78x", 0.85f to "0.85x")
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    slowRates.forEachIndexed { index, (rate, label) ->
                        SegmentedButton(
                            selected = abs(config.slowSpeechRate - rate) < 0.04f,
                            onClick = { onUpdateConfig { it.copy(slowSpeechRate = rate) } },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = slowRates.size)
                        ) {
                            Text(label)
                        }
                    }
                }

                SwitchRow(
                    title = stringResource(R.string.ear_learning_key_phrases_title),
                    description = stringResource(R.string.ear_learning_key_phrases_desc),
                    checked = config.repeatKeyPhrases,
                    onCheckedChange = { checked ->
                        onUpdateConfig { it.copy(repeatKeyPhrases = checked) }
                    }
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                Text(
                    text = stringResource(R.string.ear_learning_daily_quota_title),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                val quotas = listOf(5 to "5", 10 to "10", 15 to "15", 0 to stringResource(R.string.ear_learning_quota_unlimited))
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    quotas.forEachIndexed { index, (limit, label) ->
                        SegmentedButton(
                            selected = config.dailyQuotaLimit == limit,
                            onClick = { onUpdateConfig { it.copy(dailyQuotaLimit = limit) } },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = quotas.size)
                        ) {
                            Text(label)
                        }
                    }
                }
                HintText(
                    text = if (config.dailyQuotaLimit > 0) {
                        stringResource(
                            R.string.ear_learning_daily_quota_status,
                            learningBudget.spokenCountToday,
                            config.dailyQuotaLimit
                        )
                    } else {
                        stringResource(
                            R.string.ear_learning_daily_quota_status_unlimited,
                            learningBudget.spokenCountToday
                        )
                    },
                    color = MaterialTheme.colorScheme.primary
                )

                SwitchRow(
                    title = stringResource(R.string.ear_learning_template_decay_title),
                    description = stringResource(R.string.ear_learning_template_decay_desc),
                    checked = config.templateFamiliarityDecayEnabled,
                    onCheckedChange = { checked ->
                        onUpdateConfig { it.copy(templateFamiliarityDecayEnabled = checked) }
                    }
                )
                if (learningBudget.templateHeardCounts.values.any { it > 0 }) {
                    TextButton(onClick = onResetTemplateFamiliarity) {
                        Text(stringResource(R.string.ear_learning_reset_familiarity_button))
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                Text(
                    text = stringResource(R.string.ear_learning_evening_review_title),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                HintText(
                    text = stringResource(R.string.ear_learning_evening_review_desc, todayLearnedCount)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = {
                            reviewJsonExporter.launch(
                                suggestedEveningReviewFileName(EveningReviewExportFormat.REVIEW_JSON)
                            )
                        },
                        enabled = eveningReviewExportState !is EveningReviewExportState.Exporting,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.ear_learning_export_review_json))
                    }
                    OutlinedButton(
                        onClick = {
                            reviewMarkdownExporter.launch(
                                suggestedEveningReviewFileName(EveningReviewExportFormat.MARKDOWN)
                            )
                        },
                        enabled = eveningReviewExportState !is EveningReviewExportState.Exporting,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.ear_learning_export_review_md))
                    }
                }
                when (eveningReviewExportState) {
                    is EveningReviewExportState.Success -> HintText(
                        text = stringResource(
                            R.string.ear_learning_export_review_ok,
                            eveningReviewExportState.summary.itemCount,
                            eveningReviewExportState.summary.date
                        ),
                        color = MaterialTheme.colorScheme.primary
                    )
                    is EveningReviewExportState.Failure -> HintText(
                        text = stringResource(
                            R.string.ear_learning_export_review_failed,
                            eveningReviewExportState.reason
                        ),
                        color = MaterialTheme.colorScheme.error
                    )
                    else -> Unit
                }
            }
        }
    }

    SectionCard(title = stringResource(R.string.ear_cloud_relay_section_title)) {
        SwitchRow(
            title = stringResource(R.string.ear_cloud_relay_enable_title),
            description = stringResource(R.string.ear_cloud_relay_enable_desc),
            checked = cfEnabled,
            onCheckedChange = { checked ->
                cfEnabled = checked
                cfSavedFeedback = null
                onSaveCloudflareConfig(
                    CloudflareRelayConfig(
                        enabled = checked,
                        endpoint = cfEndpoint,
                        model = cfModel,
                        relayToken = cfToken
                    )
                )
            },
            modifier = Modifier.testTag("ear_cf_relay_enable_switch")
        )
        HintText(text = stringResource(R.string.ear_cloud_relay_privacy_hint))

        ExpandableSection(visible = cfEnabled) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = cfEndpoint,
                    onValueChange = {
                        cfEndpoint = it
                        cfSavedFeedback = null
                    },
                    label = { Text(stringResource(R.string.ear_cloud_relay_endpoint_label)) },
                    placeholder = { Text(CloudflareRelayConfig.DEFAULT_ENDPOINT) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = cfModel,
                    onValueChange = {
                        cfModel = it
                        cfSavedFeedback = null
                    },
                    label = { Text(stringResource(R.string.ear_cloud_relay_model_label)) },
                    placeholder = { Text(CloudflareRelayConfig.DEFAULT_MODEL) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = cfToken,
                    onValueChange = {
                        cfToken = it
                        cfSavedFeedback = null
                    },
                    label = { Text(stringResource(R.string.ear_cloud_relay_token_label)) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                SwitchRow(
                    title = stringResource(R.string.ear_cloud_relay_private_chats_title),
                    description = stringResource(R.string.ear_cloud_relay_private_chats_desc),
                    checked = config.allowCloudPrivateChats,
                    onCheckedChange = { checked ->
                        onUpdateConfig { it.copy(allowCloudPrivateChats = checked) }
                    }
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = {
                            cfSavedFeedback = onSaveCloudflareConfig(
                                CloudflareRelayConfig(
                                    enabled = cfEnabled,
                                    endpoint = cfEndpoint,
                                    model = cfModel,
                                    relayToken = cfToken
                                )
                            )
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.ear_cloud_relay_save_button))
                    }
                    OutlinedButton(
                        onClick = {
                            onTestCloudflareRelay(
                                CloudflareRelayConfig(
                                    enabled = cfEnabled,
                                    endpoint = cfEndpoint,
                                    model = cfModel,
                                    relayToken = cfToken
                                )
                            )
                        },
                        enabled = cloudflareTestState !is CloudflareRelayTestState.Running && cfToken.isNotBlank(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            stringResource(
                                if (cloudflareTestState is CloudflareRelayTestState.Running) {
                                    R.string.ear_cloud_relay_testing
                                } else {
                                    R.string.ear_cloud_relay_test_button
                                }
                            )
                        )
                    }
                }
                cfSavedFeedback?.let { saved ->
                    HintText(
                        text = stringResource(
                            if (saved) R.string.ear_cloud_relay_saved_ok else R.string.ear_cloud_relay_saved_failed
                        ),
                        color = if (saved) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    )
                }
                when (cloudflareTestState) {
                    is CloudflareRelayTestState.Success -> HintText(
                        text = stringResource(
                            R.string.ear_cloud_relay_test_ok,
                            cloudflareTestState.durationMillis,
                            cloudflareTestState.preview
                        ),
                        color = MaterialTheme.colorScheme.primary
                    )
                    is CloudflareRelayTestState.Failure -> HintText(
                        text = stringResource(R.string.ear_cloud_relay_test_failed, cloudflareTestState.reason),
                        color = MaterialTheme.colorScheme.error
                    )
                    else -> Unit
                }
            }
        }
    }

    SectionCard(title = stringResource(R.string.ear_briefing_tts_section)) {
        Text(
            text = stringResource(R.string.ear_briefing_tts_tier_title),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium
        )
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("ear_tts_engine_selector")
        ) {
            val engines = EarTtsEnginePreference.entries
            engines.forEachIndexed { index, pref ->
                val labelRes = when (pref) {
                    EarTtsEnginePreference.SHERPA_LIGHT -> R.string.ear_briefing_tts_tier_light
                    EarTtsEnginePreference.SHERPA_FLAGSHIP -> R.string.ear_briefing_tts_tier_flagship
                    EarTtsEnginePreference.SYSTEM -> R.string.ear_briefing_tts_tier_system
                }
                SegmentedButton(
                    selected = config.ttsEngine == pref,
                    onClick = { onUpdateConfig { it.copy(ttsEngine = pref) } },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = engines.size)
                ) {
                    Text(stringResource(labelRes))
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = ttsStatus.engineLabel ?: stringResource(R.string.ear_briefing_tts_engine_unknown),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            Tag(
                text = stringResource(ttsQualityBadgeRes(ttsStatus)),
                containerColor = when {
                    ttsStatus.quality == TtsQualityLevel.SHERPA_LOCAL_READY ||
                        ttsStatus.quality == TtsQualityLevel.GOOGLE_OFFLINE_READY ->
                        MaterialTheme.colorScheme.primaryContainer
                    ttsStatus.quality == TtsQualityLevel.SYSTEM_OFFLINE_READY ||
                        (ttsStatus.quality == TtsQualityLevel.SHERPA_NEEDS_MODEL && ttsStatus.degradedToSystem) ->
                        MaterialTheme.colorScheme.secondaryContainer
                    ttsStatus.quality == TtsQualityLevel.SHERPA_NEEDS_MODEL ||
                        ttsStatus.quality == TtsQualityLevel.NO_OFFLINE_ENGLISH_VOICE ||
                        ttsStatus.quality == TtsQualityLevel.UNAVAILABLE ->
                        MaterialTheme.colorScheme.errorContainer
                    else -> MaterialTheme.colorScheme.surfaceContainerHighest
                },
                contentColor = when {
                    ttsStatus.quality == TtsQualityLevel.SHERPA_LOCAL_READY ||
                        ttsStatus.quality == TtsQualityLevel.GOOGLE_OFFLINE_READY ->
                        MaterialTheme.colorScheme.onPrimaryContainer
                    ttsStatus.quality == TtsQualityLevel.SYSTEM_OFFLINE_READY ||
                        (ttsStatus.quality == TtsQualityLevel.SHERPA_NEEDS_MODEL && ttsStatus.degradedToSystem) ->
                        MaterialTheme.colorScheme.onSecondaryContainer
                    ttsStatus.quality == TtsQualityLevel.SHERPA_NEEDS_MODEL ||
                        ttsStatus.quality == TtsQualityLevel.NO_OFFLINE_ENGLISH_VOICE ||
                        ttsStatus.quality == TtsQualityLevel.UNAVAILABLE ->
                        MaterialTheme.colorScheme.onErrorContainer
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }

        val activeTier = config.ttsEngine.toModelTier()
        if (activeTier != null) {
            val spec = EarTtsCatalog.specFor(activeTier)
            val packState = ttsPackStates[activeTier] ?: TtsPackInstallState.NotInstalled
            val downloadMb = (spec.approximateDownloadBytes / (1024L * 1024L)).toInt()

            HintText(
                text = stringResource(
                    if (activeTier == TtsModelTier.LIGHTWEIGHT) {
                        R.string.ear_briefing_tts_light_spec_desc
                    } else {
                        R.string.ear_briefing_tts_flagship_spec_desc
                    },
                    spec.displayName,
                    downloadMb,
                    spec.approximateRamMb,
                    spec.licenseName
                )
            )

            when (packState) {
                is TtsPackInstallState.Downloading -> {
                    val percent = (packState.progress * 100f).toInt().coerceIn(0, 100)
                    val animatedProgress by animateFloatAsState(
                        targetValue = packState.progress.coerceIn(0f, 1f),
                        animationSpec = tween(durationMillis = 180),
                        label = "tts_download_progress"
                    )
                    val phaseLabel = when (packState.phase) {
                        TtsDownloadPhase.CONNECTING ->
                            stringResource(R.string.ear_briefing_tts_pack_connecting)
                        TtsDownloadPhase.RESUMING ->
                            stringResource(R.string.ear_briefing_tts_pack_resuming)
                        TtsDownloadPhase.DOWNLOADING ->
                            stringResource(R.string.ear_briefing_tts_pack_downloading_active)
                        TtsDownloadPhase.RECONNECTING ->
                            stringResource(
                                R.string.ear_briefing_tts_pack_reconnecting,
                                packState.retryAttempt,
                                packState.maxRetryAttempts
                            )
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ear_tts_download_status_panel"),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = phaseLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "$percent%",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (packState.bytesDownloaded == 0L && packState.phase != TtsDownloadPhase.DOWNLOADING) {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("ear_tts_download_progress")
                            )
                        } else {
                            LinearProgressIndicator(
                                progress = { animatedProgress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("ear_tts_download_progress")
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.ear_briefing_tts_pack_size_progress,
                                    formatDownloadSize(packState.bytesDownloaded),
                                    formatDownloadSize(packState.totalBytes)
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = formatDownloadSpeed(packState.speedBytesPerSec),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                is TtsPackInstallState.Paused -> {
                    val percent = (packState.progress * 100f).toInt().coerceIn(0, 100)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ear_tts_paused_status_panel"),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(
                                    if (packState.cancelledByUser) {
                                        R.string.ear_briefing_tts_pack_cancelled_resumable
                                    } else {
                                        R.string.ear_briefing_tts_pack_paused
                                    }
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "$percent%",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        LinearProgressIndicator(
                            progress = { packState.progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                        HintText(
                            text = stringResource(
                                R.string.ear_briefing_tts_pack_size_progress,
                                formatDownloadSize(packState.bytesDownloaded),
                                formatDownloadSize(packState.totalBytes)
                            )
                        )
                    }
                }
                TtsPackInstallState.Verifying -> {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    HintText(
                        text = stringResource(R.string.ear_briefing_tts_pack_verifying),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                is TtsPackInstallState.Ready -> {
                    HintText(
                        text = stringResource(
                            R.string.ear_briefing_tts_pack_ready_detail,
                            (packState.sizeBytes / (1024L * 1024L)).coerceAtLeast(1L),
                            packState.verifiedSha256.take(12)
                        ),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                is TtsPackInstallState.Error -> {
                    if (packState.canResume && packState.bytesDownloaded > 0L) {
                        val percent = (packState.progress * 100f).toInt().coerceIn(0, 100)
                        LinearProgressIndicator(
                            progress = { packState.progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                        HintText(
                            text = stringResource(
                                R.string.ear_briefing_tts_pack_error_resumable_progress,
                                formatDownloadSize(packState.bytesDownloaded),
                                formatDownloadSize(packState.totalBytes),
                                percent
                            )
                        )
                    }
                    HintText(
                        text = ttsErrorMessage(packState),
                        color = MaterialTheme.colorScheme.error
                    )
                }
                TtsPackInstallState.NotInstalled -> {
                    HintText(
                        text = stringResource(
                            if (ttsStatus.degradedToSystem) {
                                R.string.ear_briefing_tts_guidance_fallback_active
                            } else {
                                R.string.ear_briefing_tts_guidance_need_pack
                            }
                        )
                    )
                }
            }

            val busy = packState is TtsPackInstallState.Downloading ||
                packState is TtsPackInstallState.Verifying
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                when (packState) {
                    is TtsPackInstallState.Downloading -> {
                        FilledTonalButton(
                            onClick = {},
                            enabled = false,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("ear_tts_download_pack_button")
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(
                                    when (packState.phase) {
                                        TtsDownloadPhase.CONNECTING ->
                                            R.string.ear_briefing_tts_btn_connecting
                                        TtsDownloadPhase.RESUMING ->
                                            R.string.ear_briefing_tts_btn_resuming
                                        TtsDownloadPhase.RECONNECTING ->
                                            R.string.ear_briefing_tts_btn_reconnecting
                                        TtsDownloadPhase.DOWNLOADING ->
                                            R.string.ear_briefing_tts_btn_downloading
                                    }
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = { onPauseTtsPack(activeTier) },
                            modifier = Modifier.testTag("ear_tts_pause_pack_button")
                        ) {
                            Text(stringResource(R.string.ear_briefing_tts_pause_pack))
                        }
                        TextButton(
                            onClick = { onCancelTtsPack(activeTier) },
                            modifier = Modifier.testTag("ear_tts_cancel_pack_button")
                        ) {
                            Text(stringResource(R.string.ear_briefing_tts_cancel_pack))
                        }
                    }
                    TtsPackInstallState.Verifying -> {
                        FilledTonalButton(
                            onClick = {},
                            enabled = false,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("ear_tts_download_pack_button")
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.ear_briefing_tts_btn_verifying),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = {},
                            enabled = false,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("ear_tts_import_pack_button")
                        ) {
                            Text(stringResource(R.string.ear_briefing_tts_import_pack))
                        }
                    }
                    else -> {
                        if (packState !is TtsPackInstallState.Ready) {
                            val primaryLabelRes = when (packState) {
                                is TtsPackInstallState.Paused -> R.string.ear_briefing_tts_resume_pack
                                is TtsPackInstallState.Error -> if (packState.canResume) {
                                    R.string.ear_briefing_tts_retry_resume_pack
                                } else {
                                    R.string.ear_briefing_tts_retry_pack
                                }
                                else -> R.string.ear_briefing_tts_download_pack
                            }
                            FilledTonalButton(
                                onClick = { onDownloadTtsPack(activeTier) },
                                enabled = !busy,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("ear_tts_download_pack_button")
                            ) {
                                Text(
                                    text = stringResource(primaryLabelRes),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                pendingImportTier = activeTier
                                voicePackPicker.launch(
                                    arrayOf(
                                        "application/x-bzip2",
                                        "application/zip",
                                        "application/octet-stream",
                                        "*/*"
                                    )
                                )
                            },
                            enabled = !busy,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("ear_tts_import_pack_button")
                        ) {
                            Text(stringResource(R.string.ear_briefing_tts_import_pack))
                        }
                        if (packState is TtsPackInstallState.Ready && packState.sourceLabel != "asset_pack") {
                            TextButton(
                                onClick = { onDeleteTtsPack(activeTier) },
                                enabled = !busy,
                                modifier = Modifier.testTag("ear_tts_delete_pack_button")
                            ) {
                                Text(stringResource(R.string.ear_briefing_tts_delete_pack))
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

            Text(
                text = stringResource(R.string.ear_briefing_tts_voice_title),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            val selectedSpeakerId = config.speakerIdFor(activeTier)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                spec.voices.forEach { preset ->
                    FilterChip(
                        selected = selectedSpeakerId == preset.speakerId,
                        onClick = {
                            onUpdateConfig { current ->
                                when (activeTier) {
                                    TtsModelTier.LIGHTWEIGHT ->
                                        current.copy(ttsLightSpeakerId = preset.speakerId)
                                    TtsModelTier.FLAGSHIP ->
                                        current.copy(ttsFlagshipSpeakerId = preset.speakerId)
                                }
                            }
                        },
                        label = { Text("${preset.displayName} · ${preset.accentTag}") }
                    )
                }
            }

            HintText(
                text = stringResource(R.string.ear_briefing_tts_memory_governance_hint),
                color = MaterialTheme.colorScheme.outline
            )
        } else {
            HintText(
                text = stringResource(
                    when (ttsStatus.quality) {
                        TtsQualityLevel.GOOGLE_OFFLINE_READY -> R.string.ear_briefing_tts_guidance_google_ok
                        TtsQualityLevel.SYSTEM_OFFLINE_READY -> R.string.ear_briefing_tts_guidance_recommend_google
                        TtsQualityLevel.NO_OFFLINE_ENGLISH_VOICE -> R.string.ear_briefing_tts_guidance_missing_voice
                        TtsQualityLevel.UNAVAILABLE -> R.string.ear_briefing_tts_guidance_unavailable
                        else -> R.string.ear_briefing_tts_guidance_checking
                    }
                )
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            FilledTonalButton(
                onClick = onTestTts,
                enabled = ttsStatus.canSpeakOfflineEnglish && ttsTestState !is EarTtsTestState.Speaking,
                modifier = Modifier
                    .weight(1f)
                    .testTag("ear_tts_test_button")
            ) {
                Text(
                    stringResource(
                        if (ttsTestState is EarTtsTestState.Speaking) {
                            R.string.ear_briefing_tts_testing
                        } else {
                            R.string.ear_briefing_tts_test_button
                        }
                    )
                )
            }
            OutlinedButton(
                onClick = {
                    SystemSettings.open(
                        context,
                        listOf(
                            Intent("com.android.settings.TTS_SETTINGS"),
                            Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)
                        )
                    )
                },
                modifier = Modifier
                    .weight(1f)
                    .testTag("ear_tts_settings_button")
            ) {
                Text(stringResource(R.string.ear_briefing_tts_open_settings))
            }
        }

        ExpandableSection(
            visible = ttsTestState is EarTtsTestState.Success || ttsTestState is EarTtsTestState.Failure
        ) {
            when (ttsTestState) {
                is EarTtsTestState.Success -> {
                    val metrics = ttsTestState.result.metrics
                    val message = when {
                        metrics != null -> stringResource(
                            R.string.ear_briefing_tts_test_ok_sherpa,
                            metrics.engineLabel,
                            metrics.ttfaMillis,
                            metrics.totalSynthesisMillis
                        )
                        ttsTestState.result.usedSystemFallback ->
                            stringResource(R.string.ear_briefing_tts_test_ok_fallback)
                        else -> stringResource(R.string.ear_briefing_tts_test_ok)
                    }
                    HintText(
                        text = message,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                is EarTtsTestState.Failure -> HintText(
                    text = stringResource(R.string.ear_briefing_tts_test_failed),
                    color = MaterialTheme.colorScheme.error
                )
                else -> Unit
            }
        }
    }

    SectionCard(title = stringResource(R.string.ear_briefing_playback_section)) {
        Text(
            text = stringResource(R.string.ear_briefing_mode_title),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium
        )
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("ear_briefing_mode_selector")
        ) {
            val modes = EarPlaybackMode.entries
            modes.forEachIndexed { index, mode ->
                val labelRes = when (mode) {
                    EarPlaybackMode.ENGLISH_ONLY -> R.string.ear_briefing_mode_english_only
                    EarPlaybackMode.ENGLISH_THEN_BRIEF_ZH -> R.string.ear_briefing_mode_english_plus_zh
                }
                SegmentedButton(
                    selected = config.playbackMode == mode,
                    onClick = { onUpdateConfig { it.copy(playbackMode = mode) } },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size)
                ) {
                    Text(stringResource(labelRes))
                }
            }
        }
        HintText(
            text = stringResource(
                when (config.playbackMode) {
                    EarPlaybackMode.ENGLISH_ONLY -> R.string.ear_briefing_mode_english_only_desc
                    EarPlaybackMode.ENGLISH_THEN_BRIEF_ZH -> R.string.ear_briefing_mode_english_plus_zh_desc
                }
            )
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

        Text(
            text = stringResource(R.string.ear_briefing_speech_rate_title),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium
        )
        val rates = listOf(0.85f to "0.85x", 1.0f to "1.0x", 1.15f to "1.15x")
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            rates.forEachIndexed { index, (rate, label) ->
                SegmentedButton(
                    selected = abs(config.speechRate - rate) < 0.05f,
                    onClick = { onUpdateConfig { it.copy(speechRate = rate) } },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = rates.size)
                ) {
                    Text(label)
                }
            }
        }
    }

    SectionCard(title = stringResource(R.string.ear_briefing_filters_section)) {
        Text(
            text = stringResource(R.string.ear_briefing_scope_title),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium
        )
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("ear_briefing_scope_selector")
        ) {
            val scopes = EarBriefScope.entries
            scopes.forEachIndexed { index, scope ->
                val labelRes = when (scope) {
                    EarBriefScope.MONITORED_ONLY -> R.string.ear_briefing_scope_monitored
                    EarBriefScope.MONITORED_AND_CHAT_APPS -> R.string.ear_briefing_scope_chat_apps
                    EarBriefScope.ALL_APPS -> R.string.ear_briefing_scope_all
                }
                SegmentedButton(
                    selected = config.briefScope == scope,
                    onClick = { onUpdateConfig { it.copy(briefScope = scope) } },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = scopes.size)
                ) {
                    Text(stringResource(labelRes))
                }
            }
        }
        HintText(text = stringResource(R.string.ear_briefing_scope_desc))
        SwitchRow(
            title = stringResource(R.string.ear_briefing_hidden_content_title),
            description = stringResource(R.string.ear_briefing_hidden_content_desc),
            checked = config.announceHiddenContent,
            onCheckedChange = { checked ->
                onUpdateConfig { it.copy(announceHiddenContent = checked) }
            }
        )
        SwitchRow(
            title = stringResource(R.string.ear_briefing_only_screen_off_title),
            description = stringResource(R.string.ear_briefing_only_screen_off_desc),
            checked = config.onlyWhenLockedOrScreenOff,
            onCheckedChange = { checked ->
                onUpdateConfig { it.copy(onlyWhenLockedOrScreenOff = checked) }
            }
        )
        SwitchRow(
            title = stringResource(R.string.ear_briefing_only_high_title),
            description = stringResource(R.string.ear_briefing_only_high_desc),
            checked = config.onlyHighPriority,
            onCheckedChange = { checked ->
                onUpdateConfig { it.copy(onlyHighPriority = checked) }
            }
        )
        SwitchRow(
            title = stringResource(R.string.ear_briefing_filter_groups_title),
            description = stringResource(R.string.ear_briefing_filter_groups_desc),
            checked = config.filterGroupChats,
            onCheckedChange = { checked ->
                onUpdateConfig { it.copy(filterGroupChats = checked) }
            }
        )
        SwitchRow(
            title = stringResource(R.string.ear_briefing_mask_amounts_title),
            description = stringResource(R.string.ear_briefing_mask_amounts_desc),
            checked = config.maskChargeAmounts,
            onCheckedChange = { checked ->
                onUpdateConfig { it.copy(maskChargeAmounts = checked) }
            }
        )
        SwitchRow(
            title = stringResource(R.string.ear_briefing_allow_remote_title),
            description = stringResource(
                if (remoteAiActive) {
                    R.string.ear_briefing_allow_remote_desc_ready
                } else {
                    R.string.ear_briefing_allow_remote_desc_inactive
                }
            ),
            checked = config.allowRemoteTranslation,
            onCheckedChange = { checked ->
                onUpdateConfig { it.copy(allowRemoteTranslation = checked) }
            }
        )
        HintText(text = stringResource(R.string.ear_briefing_safety_footer))
    }

    SectionCard(title = stringResource(R.string.ear_briefing_trusted_headsets_section)) {
        HintText(text = stringResource(R.string.ear_briefing_trusted_headsets_desc))

        if (headphoneState.connectedDevices.isEmpty()) {
            HintText(
                text = stringResource(R.string.ear_briefing_no_headset_connected),
                color = MaterialTheme.colorScheme.outline
            )
        } else {
            headphoneState.connectedDevices.forEach { device ->
                val isTrusted = device.isTrusted(config.trustedBluetoothDevices)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = device.name.ifBlank { stringResource(R.string.ear_briefing_unknown_device) },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        HintText(
                            text = stringResource(
                                when {
                                    device.kind == HeadphoneKind.WIRED ->
                                        R.string.ear_briefing_device_wired_trusted
                                    isTrusted ->
                                        R.string.ear_briefing_device_bt_trusted
                                    else ->
                                        R.string.ear_briefing_device_bt_untrusted
                                }
                            )
                        )
                    }
                    if (device.kind == HeadphoneKind.BLUETOOTH && !isTrusted) {
                        FilledTonalButton(
                            enabled = device.normalizedName.isNotEmpty(),
                            onClick = { onTrustBluetoothDevice(device.normalizedName) },
                            modifier = Modifier.testTag("ear_trust_current_bt_button")
                        ) {
                            Text(stringResource(R.string.ear_briefing_trust_button))
                        }
                    } else {
                        Tag(
                            text = stringResource(R.string.ear_briefing_trusted_badge),
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

        Text(
            text = stringResource(R.string.ear_briefing_saved_bt_title),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium
        )
        val sortedTrusted = remember(config.trustedBluetoothDevices) {
            config.trustedBluetoothDevices.sorted()
        }
        if (sortedTrusted.isEmpty()) {
            HintText(text = stringResource(R.string.ear_briefing_saved_bt_empty))
        } else {
            sortedTrusted.forEach { name ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = name,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    if (trustedBt.any { it.normalizedName.equals(name, ignoreCase = true) }) {
                        Tag(text = stringResource(R.string.ear_briefing_connected_badge))
                    }
                    IconButton(
                        onClick = { onRemoveTrustedBluetoothDevice(name) },
                        modifier = Modifier.testTag("ear_remove_bt_$name")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.ear_briefing_remove_trusted_cd, name),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = manualDeviceName,
                onValueChange = { manualDeviceName = it },
                label = { Text(stringResource(R.string.ear_briefing_add_bt_label)) },
                placeholder = { Text(stringResource(R.string.ear_briefing_add_bt_placeholder)) },
                singleLine = true,
                modifier = Modifier
                    .weight(1f)
                    .testTag("ear_add_bt_input")
            )
            FilledTonalButton(
                onClick = {
                    val trimmed = manualDeviceName.trim()
                    if (trimmed.isNotEmpty()) {
                        onTrustBluetoothDevice(trimmed)
                        manualDeviceName = ""
                    }
                },
                enabled = manualDeviceName.isNotBlank(),
                modifier = Modifier.testTag("ear_add_bt_button")
            ) {
                Text(stringResource(R.string.ear_briefing_add_button))
            }
        }
    }
}

private fun ttsQualityBadgeRes(status: TtsEngineStatus): Int = when (status.quality) {
    TtsQualityLevel.SHERPA_LOCAL_READY -> R.string.ear_briefing_tts_badge_sherpa_ready
    TtsQualityLevel.SHERPA_NEEDS_MODEL -> if (status.degradedToSystem) {
        R.string.ear_briefing_tts_badge_fallback
    } else {
        R.string.ear_briefing_tts_badge_need_pack
    }
    TtsQualityLevel.GOOGLE_OFFLINE_READY -> R.string.ear_briefing_tts_badge_google
    TtsQualityLevel.SYSTEM_OFFLINE_READY -> R.string.ear_briefing_tts_badge_system
    TtsQualityLevel.NO_OFFLINE_ENGLISH_VOICE -> R.string.ear_briefing_tts_badge_missing
    TtsQualityLevel.UNAVAILABLE -> R.string.ear_briefing_tts_badge_unavailable
    TtsQualityLevel.INITIALIZING -> R.string.ear_briefing_tts_badge_checking
}

@Composable
private fun ttsErrorMessage(error: TtsPackInstallState.Error): String = when (error.failureKind) {
    TtsDownloadFailureKind.NETWORK_UNAVAILABLE ->
        stringResource(R.string.ear_briefing_tts_error_network_unavailable, error.reason)
    TtsDownloadFailureKind.TIMEOUT ->
        stringResource(R.string.ear_briefing_tts_error_timeout, error.reason)
    TtsDownloadFailureKind.HTTP_ERROR ->
        stringResource(R.string.ear_briefing_tts_error_http, error.reason)
    TtsDownloadFailureKind.IO_ERROR ->
        stringResource(R.string.ear_briefing_tts_error_io, error.reason)
    TtsDownloadFailureKind.INTEGRITY_MISMATCH ->
        stringResource(R.string.ear_briefing_tts_error_integrity)
    TtsDownloadFailureKind.EXTRACTION_ERROR,
    TtsDownloadFailureKind.UNKNOWN ->
        stringResource(R.string.ear_briefing_tts_pack_error, error.reason)
}

internal fun formatDownloadSize(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    val mb = safe / (1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f MB", mb)
}

internal fun formatDownloadSpeed(bytesPerSec: Long): String {
    val safe = bytesPerSec.coerceAtLeast(0L)
    return when {
        safe == 0L -> "0 KB/s"
        safe >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB/s", safe / (1024.0 * 1024.0))
        else -> String.format(Locale.US, "%d KB/s", (safe / 1024L).coerceAtLeast(1L))
    }
}
