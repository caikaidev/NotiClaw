package dev.ian.noticlaw.ui.settings

import android.content.Intent
import android.speech.tts.TextToSpeech
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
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
import dev.ian.noticlaw.domain.ear.HeadphoneConnectionState
import dev.ian.noticlaw.domain.ear.HeadphoneKind
import dev.ian.noticlaw.ear.TtsEngineStatus
import dev.ian.noticlaw.ear.TtsQualityLevel
import dev.ian.noticlaw.ui.components.ExpandableSection
import dev.ian.noticlaw.ui.components.HintText
import dev.ian.noticlaw.ui.components.SectionCard
import dev.ian.noticlaw.ui.components.SwitchRow
import dev.ian.noticlaw.ui.components.Tag
import dev.ian.noticlaw.ui.onboarding.SystemSettings
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EarBriefingSettingsSection(
    config: EarBriefingConfig,
    headphoneState: HeadphoneConnectionState,
    ttsStatus: TtsEngineStatus,
    ttsTestState: EarTtsTestState,
    remoteAiActive: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onUpdateConfig: ((EarBriefingConfig) -> EarBriefingConfig) -> Unit,
    onTrustBluetoothDevice: (String) -> Unit,
    onRemoveTrustedBluetoothDevice: (String) -> Unit,
    onRefreshDevicesAndTts: () -> Unit,
    onTestTts: () -> Unit
) {
    val context = LocalContext.current
    var manualDeviceName by remember { mutableStateOf("") }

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

    SectionCard(title = stringResource(R.string.ear_briefing_tts_section)) {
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
                text = stringResource(ttsQualityBadgeRes(ttsStatus.quality)),
                containerColor = when (ttsStatus.quality) {
                    TtsQualityLevel.GOOGLE_OFFLINE_READY -> MaterialTheme.colorScheme.primaryContainer
                    TtsQualityLevel.SYSTEM_OFFLINE_READY -> MaterialTheme.colorScheme.secondaryContainer
                    TtsQualityLevel.NO_OFFLINE_ENGLISH_VOICE,
                    TtsQualityLevel.UNAVAILABLE -> MaterialTheme.colorScheme.errorContainer
                    TtsQualityLevel.INITIALIZING -> MaterialTheme.colorScheme.surfaceContainerHighest
                },
                contentColor = when (ttsStatus.quality) {
                    TtsQualityLevel.GOOGLE_OFFLINE_READY -> MaterialTheme.colorScheme.onPrimaryContainer
                    TtsQualityLevel.SYSTEM_OFFLINE_READY -> MaterialTheme.colorScheme.onSecondaryContainer
                    TtsQualityLevel.NO_OFFLINE_ENGLISH_VOICE,
                    TtsQualityLevel.UNAVAILABLE -> MaterialTheme.colorScheme.onErrorContainer
                    TtsQualityLevel.INITIALIZING -> MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }

        HintText(
            text = stringResource(
                when (ttsStatus.quality) {
                    TtsQualityLevel.GOOGLE_OFFLINE_READY -> R.string.ear_briefing_tts_guidance_google_ok
                    TtsQualityLevel.SYSTEM_OFFLINE_READY -> R.string.ear_briefing_tts_guidance_recommend_google
                    TtsQualityLevel.NO_OFFLINE_ENGLISH_VOICE -> R.string.ear_briefing_tts_guidance_missing_voice
                    TtsQualityLevel.UNAVAILABLE -> R.string.ear_briefing_tts_guidance_unavailable
                    TtsQualityLevel.INITIALIZING -> R.string.ear_briefing_tts_guidance_checking
                }
            )
        )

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

        ExpandableSection(visible = ttsTestState is EarTtsTestState.Success || ttsTestState is EarTtsTestState.Failure) {
            when (ttsTestState) {
                EarTtsTestState.Success -> HintText(
                    text = stringResource(R.string.ear_briefing_tts_test_ok),
                    color = MaterialTheme.colorScheme.primary
                )
                is EarTtsTestState.Failure -> HintText(
                    text = stringResource(R.string.ear_briefing_tts_test_failed),
                    color = MaterialTheme.colorScheme.error
                )
                else -> Unit
            }
        }
    }
}

private fun ttsQualityBadgeRes(quality: TtsQualityLevel): Int = when (quality) {
    TtsQualityLevel.GOOGLE_OFFLINE_READY -> R.string.ear_briefing_tts_badge_google
    TtsQualityLevel.SYSTEM_OFFLINE_READY -> R.string.ear_briefing_tts_badge_system
    TtsQualityLevel.NO_OFFLINE_ENGLISH_VOICE -> R.string.ear_briefing_tts_badge_missing
    TtsQualityLevel.UNAVAILABLE -> R.string.ear_briefing_tts_badge_unavailable
    TtsQualityLevel.INITIALIZING -> R.string.ear_briefing_tts_badge_checking
}
