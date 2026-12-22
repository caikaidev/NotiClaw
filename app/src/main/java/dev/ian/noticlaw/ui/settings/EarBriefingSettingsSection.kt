package dev.ian.noticlaw.ui.settings

import android.content.Intent
import android.net.Uri
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.ui.unit.dp
import dev.ian.noticlaw.R
import dev.ian.noticlaw.domain.ear.EarBriefingConfig
import dev.ian.noticlaw.domain.ear.EarPlaybackMode
import dev.ian.noticlaw.domain.ear.EarTtsCatalog
import dev.ian.noticlaw.domain.ear.EarTtsEnginePreference
import dev.ian.noticlaw.domain.ear.HeadphoneConnectionState
import dev.ian.noticlaw.domain.ear.HeadphoneKind
import dev.ian.noticlaw.domain.ear.TtsModelTier
import dev.ian.noticlaw.ear.TtsEngineStatus
import dev.ian.noticlaw.ear.TtsPackInstallState
import dev.ian.noticlaw.ear.TtsQualityLevel
import dev.ian.noticlaw.ui.components.ExpandableSection
import dev.ian.noticlaw.ui.components.HintText
import dev.ian.noticlaw.ui.components.SectionCard
import dev.ian.noticlaw.ui.components.SwitchRow
import dev.ian.noticlaw.ui.components.Tag
import dev.ian.noticlaw.ui.onboarding.SystemSettings
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EarBriefingSettingsSection(
    config: EarBriefingConfig,
    headphoneState: HeadphoneConnectionState,
    ttsStatus: TtsEngineStatus,
    ttsPackStates: Map<TtsModelTier, TtsPackInstallState>,
    ttsTestState: EarTtsTestState,
    remoteAiActive: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onUpdateConfig: ((EarBriefingConfig) -> EarBriefingConfig) -> Unit,
    onTrustBluetoothDevice: (String) -> Unit,
    onRemoveTrustedBluetoothDevice: (String) -> Unit,
    onRefreshDevicesAndTts: () -> Unit,
    onTestTts: () -> Unit,
    onDownloadTtsPack: (TtsModelTier) -> Unit,
    onImportTtsPack: (TtsModelTier, Uri) -> Unit,
    onDeleteTtsPack: (TtsModelTier) -> Unit
) {
    val context = LocalContext.current
    var manualDeviceName by remember { mutableStateOf("") }
    var pendingImportTier by remember { mutableStateOf(TtsModelTier.LIGHTWEIGHT) }

    val voicePackPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onImportTtsPack(pendingImportTier, uri)
        }
    }

    LaunchedEffect(Unit) {
        onRefreshDevicesAndTts()
    }

    SectionCard {
        SwitchRow(
            title = stringResource(R.string.ear_briefing_enable),
            description = stringResource(R.string.ear_briefing_enable_desc),
            checked = config.enabled,
            onCheckedChange = onToggleEnabled,
            modifier = Modifier.testTag("ear_briefing_enable_switch")
        )
        HintText(
            text = stringResource(R.string.ear_briefing_media_rule_hint),
            color = MaterialTheme.colorScheme.primary
        )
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
                    LinearProgressIndicator(
                        progress = { packState.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    HintText(
                        text = stringResource(
                            R.string.ear_briefing_tts_pack_downloading,
                            (packState.progress * 100f).toInt()
                        ),
                        color = MaterialTheme.colorScheme.primary
                    )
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
                    HintText(
                        text = stringResource(
                            R.string.ear_briefing_tts_pack_error,
                            packState.reason
                        ),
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
                if (packState !is TtsPackInstallState.Ready) {
                    FilledTonalButton(
                        onClick = { onDownloadTtsPack(activeTier) },
                        enabled = !busy,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("ear_tts_download_pack_button")
                    ) {
                        Text(stringResource(R.string.ear_briefing_tts_download_pack))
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
            val trustedBtIds = headphoneState
                .trustedBluetoothDevices(config.trustedBluetoothDevices)
                .map { it.id }
                .toSet()
            headphoneState.connectedDevices.forEach { device ->
                val isTrusted = device.kind == HeadphoneKind.WIRED || device.id in trustedBtIds
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = device.name,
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
