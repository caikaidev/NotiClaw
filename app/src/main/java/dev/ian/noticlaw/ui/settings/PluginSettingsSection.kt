package dev.ian.noticlaw.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.ian.noticlaw.R
import dev.ian.noticlaw.domain.plugin.AiModelDecisionPlugin
import dev.ian.noticlaw.domain.plugin.FastRuleDecisionPlugin
import dev.ian.noticlaw.domain.plugin.PluginExecutionMode
import dev.ian.noticlaw.domain.plugin.PluginStage
import dev.ian.noticlaw.domain.plugin.TextNormalizerEnricherPlugin
import dev.ian.noticlaw.plugin.CorpusCollectorSinkPlugin
import dev.ian.noticlaw.plugin.EarBriefingSinkPlugin
import dev.ian.noticlaw.plugin.ForwardSinkPlugin
import dev.ian.noticlaw.plugin.PluginDescriptor
import dev.ian.noticlaw.ui.components.HintText
import dev.ian.noticlaw.ui.components.SectionCard
import dev.ian.noticlaw.ui.components.Tag

@Composable
internal fun PluginSettingsSection(
    plugins: List<PluginDescriptor>,
    onTogglePlugin: (String, Boolean) -> Unit,
    onMovePlugin: (String, Boolean) -> Unit,
    onResetDefaults: () -> Unit
) {
    SectionCard(title = stringResource(R.string.plugins_overview_title)) {
        HintText(text = stringResource(R.string.plugins_overview_desc))
    }

    PluginStage.entries.forEach { stage ->
        val stagePlugins = plugins.filter { it.stage == stage }
        if (stagePlugins.isNotEmpty()) {
            PluginStageCard(
                stage = stage,
                plugins = stagePlugins,
                onTogglePlugin = onTogglePlugin,
                onMovePlugin = onMovePlugin
            )
        }
    }

    OutlinedButton(
        onClick = onResetDefaults,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("plugins_reset_defaults_button")
    ) {
        Text(stringResource(R.string.plugins_reset_defaults))
    }
}

@Composable
private fun PluginStageCard(
    stage: PluginStage,
    plugins: List<PluginDescriptor>,
    onTogglePlugin: (String, Boolean) -> Unit,
    onMovePlugin: (String, Boolean) -> Unit
) {
    val stageTitle = when (stage) {
        PluginStage.ENRICH -> stringResource(R.string.plugins_stage_enrich_title)
        PluginStage.DECISION -> stringResource(R.string.plugins_stage_decision_title)
        PluginStage.POST_ACTION -> stringResource(R.string.plugins_stage_post_action_title)
    }
    val stageDesc = when (stage) {
        PluginStage.ENRICH -> stringResource(R.string.plugins_stage_enrich_desc)
        PluginStage.DECISION -> stringResource(R.string.plugins_stage_decision_desc)
        PluginStage.POST_ACTION -> stringResource(R.string.plugins_stage_post_action_desc)
    }
    val isSerialStage = stage != PluginStage.POST_ACTION

    SectionCard(title = stageTitle) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Tag(
                text = if (isSerialStage) {
                    stringResource(R.string.plugins_mode_serial)
                } else {
                    stringResource(R.string.plugins_mode_parallel)
                },
                containerColor = if (isSerialStage) {
                    MaterialTheme.colorScheme.secondaryContainer
                } else {
                    MaterialTheme.colorScheme.primaryContainer
                },
                contentColor = if (isSerialStage) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                    MaterialTheme.colorScheme.onPrimaryContainer
                }
            )
            HintText(
                text = stageDesc,
                modifier = Modifier.weight(1f)
            )
        }

        plugins.forEachIndexed { index, descriptor ->
            if (index > 0) {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                )
            }
            PluginRow(
                descriptor = descriptor,
                canMoveUp = isSerialStage && index > 0,
                canMoveDown = isSerialStage && index < plugins.lastIndex,
                showOrderControls = isSerialStage && plugins.size > 1,
                onToggle = { enabled -> onTogglePlugin(descriptor.id, enabled) },
                onMoveUp = { onMovePlugin(descriptor.id, true) },
                onMoveDown = { onMovePlugin(descriptor.id, false) }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PluginRow(
    descriptor: PluginDescriptor,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    showOrderControls: Boolean,
    onToggle: (Boolean) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val title = localizedPluginTitle(descriptor)
    val description = localizedPluginDescription(descriptor)
    val timeoutSeconds = (descriptor.timeoutMillis / 1_000L).coerceAtLeast(1L)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .testTag("plugin_row_${descriptor.id}"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium
                )
                HintText(text = description)
            }
            Switch(
                checked = descriptor.enabled,
                onCheckedChange = { next ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onToggle(next)
                },
                enabled = descriptor.canDisable,
                modifier = Modifier.testTag("plugin_switch_${descriptor.id}")
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                Tag(
                    text = if (descriptor.executionMode == PluginExecutionMode.SERIAL) {
                        stringResource(R.string.plugins_priority_badge, descriptor.effectivePriority)
                    } else {
                        stringResource(R.string.plugins_mode_parallel)
                    },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Tag(
                    text = if (descriptor.egressTarget != null) {
                        stringResource(R.string.plugins_egress_gated)
                    } else {
                        stringResource(R.string.plugins_local_only)
                    },
                    containerColor = if (descriptor.egressTarget != null) {
                        MaterialTheme.colorScheme.tertiaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    },
                    contentColor = if (descriptor.egressTarget != null) {
                        MaterialTheme.colorScheme.onTertiaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                Tag(
                    text = stringResource(R.string.plugins_timeout_badge, timeoutSeconds),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (showOrderControls) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onMoveUp,
                        enabled = canMoveUp,
                        modifier = Modifier.testTag("plugin_move_up_${descriptor.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowUp,
                            contentDescription = stringResource(R.string.plugins_move_up_cd, title),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = onMoveDown,
                        enabled = canMoveDown,
                        modifier = Modifier.testTag("plugin_move_down_${descriptor.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = stringResource(R.string.plugins_move_down_cd, title),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun localizedPluginTitle(descriptor: PluginDescriptor): String = when (descriptor.id) {
    TextNormalizerEnricherPlugin.PLUGIN_ID -> stringResource(R.string.plugin_text_normalizer_title)
    FastRuleDecisionPlugin.PLUGIN_ID -> stringResource(R.string.plugin_fast_rule_title)
    AiModelDecisionPlugin.PLUGIN_ID -> stringResource(R.string.plugin_ai_model_title)
    ForwardSinkPlugin.PLUGIN_ID -> stringResource(R.string.plugin_forward_sink_title)
    CorpusCollectorSinkPlugin.PLUGIN_ID -> stringResource(R.string.plugin_corpus_sink_title)
    EarBriefingSinkPlugin.PLUGIN_ID -> stringResource(R.string.plugin_ear_briefing_sink_title)
    else -> descriptor.displayName
}

@Composable
private fun localizedPluginDescription(descriptor: PluginDescriptor): String = when (descriptor.id) {
    TextNormalizerEnricherPlugin.PLUGIN_ID -> stringResource(R.string.plugin_text_normalizer_desc)
    FastRuleDecisionPlugin.PLUGIN_ID -> stringResource(R.string.plugin_fast_rule_desc)
    AiModelDecisionPlugin.PLUGIN_ID -> stringResource(R.string.plugin_ai_model_desc)
    ForwardSinkPlugin.PLUGIN_ID -> stringResource(R.string.plugin_forward_sink_desc)
    CorpusCollectorSinkPlugin.PLUGIN_ID -> stringResource(R.string.plugin_corpus_sink_desc)
    EarBriefingSinkPlugin.PLUGIN_ID -> stringResource(R.string.plugin_ear_briefing_sink_desc)
    else -> descriptor.description
}
