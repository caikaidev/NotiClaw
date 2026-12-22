package dev.ian.noticlaw.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ian.noticlaw.BuildConfig
import dev.ian.noticlaw.R
import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.message.ChargeRules
import dev.ian.noticlaw.forward.BarkConfig
import dev.ian.noticlaw.forward.ForwardConfig
import dev.ian.noticlaw.forward.ForwardPreset
import dev.ian.noticlaw.forward.ForwardRule
import dev.ian.noticlaw.forward.ForwardTargetType
import dev.ian.noticlaw.forward.TelegramConfig
import dev.ian.noticlaw.forward.WebhookConfig
import dev.ian.noticlaw.forward.isHttpsUrl
import dev.ian.noticlaw.ui.components.ExpandableSection
import dev.ian.noticlaw.ui.components.HintText
import dev.ian.noticlaw.ui.components.SectionCard
import dev.ian.noticlaw.ui.components.SwitchRow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ForwardSettingsSection(
    config: ForwardConfig,
    testState: ForwardTestState,
    onSave: (ForwardConfig) -> Boolean,
    onTest: (ForwardTargetType) -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    var showRiskDialog by remember { mutableStateOf(false) }
    var barkServer by remember(config.bark.serverUrl) { mutableStateOf(config.bark.serverUrl) }
    var barkKey by remember(config.bark.deviceKey) { mutableStateOf(config.bark.deviceKey) }
    var webhookUrl by remember(config.webhook.url) { mutableStateOf(config.webhook.url) }
    var telegramToken by remember(config.telegram.botToken) { mutableStateOf(config.telegram.botToken) }
    var telegramChat by remember(config.telegram.chatId) { mutableStateOf(config.telegram.chatId) }
    var packages by remember(config.rule.packages) {
        mutableStateOf(config.rule.packages.sorted().joinToString(", "))
    }
    var senderPattern by remember(config.rule.senderPattern) { mutableStateOf(config.rule.senderPattern) }
    var keywordPattern by remember(config.rule.keywordPattern) { mutableStateOf(config.rule.keywordPattern) }
    var presets by remember(config.rule.presets) { mutableStateOf(config.rule.presets) }
    var onlyLocked by remember(config.rule.onlyWhenLockedOrScreenOff) {
        mutableStateOf(config.rule.onlyWhenLockedOrScreenOff)
    }
    var confirmDelaySeconds by remember(config.rule.confirmDelaySeconds) {
        mutableIntStateOf(config.rule.confirmDelaySeconds)
    }
    var minAwayMinutes by remember(config.rule.minAwayMinutes) {
        mutableIntStateOf(config.rule.minAwayMinutes)
    }
    var minPriority by remember(config.rule.minPriority) { mutableStateOf(config.rule.minPriority) }
    var targets by remember(config.rule.targets) { mutableStateOf(config.rule.targets) }
    var chargeEnabled by remember(config.charge.enabled) { mutableStateOf(config.charge.enabled) }
    var chargeHighPriority by remember(config.charge.forwardHighPriority) {
        mutableStateOf(config.charge.forwardHighPriority)
    }
    var chargeLocalAlert by remember(config.charge.localAlert) { mutableStateOf(config.charge.localAlert) }
    var chargeKeywords by remember(config.charge.keywords) {
        mutableStateOf(ChargeRules.formatList(config.charge.keywords))
    }
    var chargeExcludes by remember(config.charge.excludeKeywords) {
        mutableStateOf(ChargeRules.formatList(config.charge.excludeKeywords))
    }
    var chargeMerchants by remember(config.charge.merchants) {
        mutableStateOf(ChargeRules.formatList(config.charge.merchants))
    }
    var savedMessage by remember { mutableStateOf<String?>(null) }
    var smsGranted by remember { mutableStateOf(hasSmsPermissions(context)) }
    val smsPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { smsGranted = hasSmsPermissions(context) }

    val draftRule = ForwardRule(
        packages = packages.split(',', '\n', ' ').map(String::trim).filter(String::isNotEmpty).toSet(),
        senderPattern = senderPattern,
        keywordPattern = keywordPattern,
        presets = presets,
        onlyWhenLockedOrScreenOff = onlyLocked,
        confirmDelaySeconds = confirmDelaySeconds,
        minAwayMinutes = minAwayMinutes,
        minPriority = minPriority,
        targets = targets
    )
    val senderInvalid = draftRule.copy(keywordPattern = "").invalidPattern() != null
    val keywordInvalid = draftRule.copy(senderPattern = "").invalidPattern() != null
    val barkInvalid = barkServer.isNotBlank() && !isHttpsUrl(barkServer)
    val webhookInvalid = webhookUrl.isNotBlank() && !isHttpsUrl(webhookUrl)
    val canSave = !senderInvalid && !keywordInvalid && !barkInvalid && !webhookInvalid
    val draftCharge = ChargeRules(
        enabled = chargeEnabled,
        forwardHighPriority = chargeHighPriority,
        localAlert = chargeLocalAlert,
        keywords = ChargeRules.parseList(chargeKeywords),
        excludeKeywords = ChargeRules.parseList(chargeExcludes),
        merchants = ChargeRules.parseList(chargeMerchants)
    )
    val draftConfig = config.copy(
        rule = draftRule,
        charge = draftCharge,
        bark = BarkConfig(barkServer, barkKey),
        webhook = WebhookConfig(webhookUrl),
        telegram = TelegramConfig(telegramToken, telegramChat)
    )
    val testRunning = testState is ForwardTestState.Running
    val testActions = ForwardTargetType.entries.associateWith { type ->
        forwardTestAction(
            saved = config,
            draft = draftConfig,
            type = type,
            draftValid = canSave,
            testRunning = testRunning
        )
    }
    val saveAndTest: (ForwardTargetType) -> Unit = { type ->
        when (testActions.getValue(type)) {
            ForwardTestAction.UNAVAILABLE -> Unit
            ForwardTestAction.TEST -> onTest(type)
            ForwardTestAction.SAVE_THEN_TEST -> {
                val saved = onSave(draftConfig)
                savedMessage = resources.getString(
                    if (saved) R.string.forward_saved else R.string.forward_save_failed
                )
                if (saved) onTest(type)
            }
        }
    }

    SectionCard {
        SwitchRow(
            title = stringResource(R.string.forward_enable),
            description = stringResource(R.string.forward_disclosure),
            checked = config.enabled,
            onCheckedChange = { enabled ->
                when {
                    !enabled -> onSave(config.copy(enabled = false))
                    config.riskAcknowledged -> onSave(config.copy(enabled = true))
                    else -> showRiskDialog = true
                }
            }
        )
    }

    SectionCard(title = stringResource(R.string.charge_rules_title)) {
        SwitchRow(
            title = stringResource(R.string.charge_rules_enable),
            description = stringResource(R.string.charge_rules_enable_desc),
            checked = chargeEnabled,
            onCheckedChange = { chargeEnabled = it; savedMessage = null },
            modifier = Modifier.testTag("charge_rules_switch")
        )
        ExpandableSection(visible = chargeEnabled) {
            SwitchRow(
                title = stringResource(R.string.charge_rules_high_priority),
                description = stringResource(R.string.charge_rules_high_priority_desc),
                checked = chargeHighPriority,
                onCheckedChange = { chargeHighPriority = it; savedMessage = null }
            )
            SwitchRow(
                title = stringResource(R.string.charge_rules_local_alert),
                description = stringResource(R.string.charge_rules_local_alert_desc),
                checked = chargeLocalAlert,
                onCheckedChange = { chargeLocalAlert = it; savedMessage = null }
            )
            OutlinedTextField(
                value = chargeKeywords,
                onValueChange = { chargeKeywords = it; savedMessage = null },
                label = { Text(stringResource(R.string.charge_rules_keywords_label)) },
                supportingText = { Text(stringResource(R.string.charge_rules_list_hint)) },
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = chargeExcludes,
                onValueChange = { chargeExcludes = it; savedMessage = null },
                label = { Text(stringResource(R.string.charge_rules_excludes_label)) },
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = chargeMerchants,
                onValueChange = { chargeMerchants = it; savedMessage = null },
                label = { Text(stringResource(R.string.charge_rules_merchants_label)) },
                modifier = Modifier.fillMaxWidth()
            )
            TextButton(
                onClick = {
                    chargeKeywords = ChargeRules.formatList(ChargeRules.DEFAULT_KEYWORDS)
                    chargeExcludes = ChargeRules.formatList(ChargeRules.DEFAULT_EXCLUDE_KEYWORDS)
                    chargeMerchants = ChargeRules.formatList(ChargeRules.DEFAULT_MERCHANTS)
                    savedMessage = null
                },
                modifier = Modifier.align(Alignment.End)
            ) { Text(stringResource(R.string.charge_rules_reset)) }
        }
        OutlinedButton(
            onClick = {
                val saved = onSave(config.copy(charge = draftCharge))
                savedMessage = resources.getString(
                    if (saved) R.string.forward_saved else R.string.forward_save_failed
                )
            },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("charge_rules_save_button")
        ) { Text(stringResource(R.string.charge_rules_save)) }
        if (!config.enabled) {
            savedMessage?.let { HintText(it, color = MaterialTheme.colorScheme.primary) }
        }
    }

    ExpandableSection(visible = config.enabled) {
        Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
            SectionCard(title = stringResource(R.string.forward_targets_title)) {
                ForwardTargetEditor(
                    label = stringResource(R.string.forward_target_bark),
                    selected = ForwardTargetType.BARK in targets,
                    onSelectedChange = { targets = targets.toggle(ForwardTargetType.BARK, it) },
                    targetType = ForwardTargetType.BARK,
                    testAction = testActions.getValue(ForwardTargetType.BARK),
                    onTest = saveAndTest
                )
                ExpandableSection(visible = ForwardTargetType.BARK in targets) {
                    OutlinedTextField(
                        value = barkServer,
                        onValueChange = { barkServer = it; savedMessage = null },
                        label = { Text(stringResource(R.string.forward_bark_server_label)) },
                        isError = barkInvalid,
                        supportingText = if (barkInvalid) {
                            { Text(stringResource(R.string.forward_https_required)) }
                        } else {
                            null
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = barkKey,
                        onValueChange = { barkKey = it; savedMessage = null },
                        label = { Text(stringResource(R.string.forward_bark_key_label)) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                ForwardTargetEditor(
                    label = stringResource(R.string.forward_target_webhook),
                    selected = ForwardTargetType.WEBHOOK in targets,
                    onSelectedChange = { targets = targets.toggle(ForwardTargetType.WEBHOOK, it) },
                    targetType = ForwardTargetType.WEBHOOK,
                    testAction = testActions.getValue(ForwardTargetType.WEBHOOK),
                    onTest = saveAndTest
                )
                ExpandableSection(visible = ForwardTargetType.WEBHOOK in targets) {
                    OutlinedTextField(
                        value = webhookUrl,
                        onValueChange = { webhookUrl = it; savedMessage = null },
                        label = { Text(stringResource(R.string.forward_webhook_url_label)) },
                        isError = webhookInvalid,
                        supportingText = if (webhookInvalid) {
                            { Text(stringResource(R.string.forward_https_required)) }
                        } else {
                            null
                        },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                ForwardTargetEditor(
                    label = stringResource(R.string.forward_target_telegram),
                    selected = ForwardTargetType.TELEGRAM in targets,
                    onSelectedChange = { targets = targets.toggle(ForwardTargetType.TELEGRAM, it) },
                    targetType = ForwardTargetType.TELEGRAM,
                    testAction = testActions.getValue(ForwardTargetType.TELEGRAM),
                    onTest = saveAndTest
                )
                ExpandableSection(visible = ForwardTargetType.TELEGRAM in targets) {
                    OutlinedTextField(
                        value = telegramToken,
                        onValueChange = { telegramToken = it; savedMessage = null },
                        label = { Text(stringResource(R.string.forward_telegram_token_label)) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = telegramChat,
                        onValueChange = { telegramChat = it; savedMessage = null },
                        label = { Text(stringResource(R.string.forward_telegram_chat_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (testActions.any { (type, action) ->
                        type in targets && action == ForwardTestAction.SAVE_THEN_TEST
                    }
                ) {
                    HintText(
                        text = stringResource(R.string.forward_test_saves_first),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("forward_test_saves_first_hint")
                    )
                }
                when (testState) {
                    ForwardTestState.Idle -> HintText(stringResource(R.string.forward_secret_storage_hint))
                    is ForwardTestState.Running -> HintText(stringResource(R.string.forward_testing))
                    is ForwardTestState.Success -> HintText(
                        text = stringResource(R.string.forward_test_success, testState.target.label()),
                        color = MaterialTheme.colorScheme.primary
                    )
                    is ForwardTestState.Failure -> HintText(
                        text = stringResource(
                            R.string.forward_test_failed,
                            testState.target.label(),
                            testState.reason
                        ),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            SectionCard {
                SwitchRow(
                    title = stringResource(R.string.forward_sms_source),
                    description = stringResource(R.string.forward_sms_source_desc),
                    checked = config.smsEnabled,
                    onCheckedChange = { onSave(config.copy(smsEnabled = it)) },
                    modifier = Modifier.testTag("forward_sms_source_switch")
                )
            }

            SectionCard(title = stringResource(R.string.forward_rule_title)) {
                HintText(stringResource(R.string.forward_rule_presets_title))
                listOf(
                    ForwardPreset.VERIFICATION_CODE to R.string.forward_preset_verification_code,
                    ForwardPreset.URGENT_NOTICE to R.string.forward_preset_urgent_notice
                ).forEach { (preset, label) ->
                    CheckboxRow(
                        text = stringResource(label),
                        checked = preset in presets,
                        onCheckedChange = {
                            presets = if (it) presets + preset else presets - preset
                            savedMessage = null
                        }
                    )
                }
                ExpandableSection(visible = ForwardPreset.VERIFICATION_CODE in presets) {
                    HintText(
                        text = stringResource(R.string.forward_verification_code_warning),
                        color = MaterialTheme.colorScheme.error
                    )
                }
                OutlinedTextField(
                    value = keywordPattern,
                    onValueChange = { keywordPattern = it; savedMessage = null },
                    label = { Text(stringResource(R.string.forward_rule_keyword_label)) },
                    isError = keywordInvalid,
                    supportingText = if (keywordInvalid) {
                        { Text(stringResource(R.string.forward_rule_regex_invalid)) }
                    } else {
                        null
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = senderPattern,
                    onValueChange = { senderPattern = it; savedMessage = null },
                    label = { Text(stringResource(R.string.forward_rule_sender_label)) },
                    isError = senderInvalid,
                    supportingText = if (senderInvalid) {
                        { Text(stringResource(R.string.forward_rule_regex_invalid)) }
                    } else {
                        null
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = packages,
                    onValueChange = { packages = it; savedMessage = null },
                    label = { Text(stringResource(R.string.forward_rule_packages_label)) },
                    supportingText = { Text(stringResource(R.string.forward_rule_packages_hint)) },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            SectionCard(title = stringResource(R.string.forward_presence_title)) {
                SwitchRow(
                    title = stringResource(R.string.forward_rule_only_locked),
                    description = stringResource(R.string.forward_rule_only_locked_desc),
                    checked = onlyLocked,
                    onCheckedChange = { onlyLocked = it; savedMessage = null }
                )
                ExpandableSection(visible = onlyLocked) {
                    ChoiceChips(
                        label = stringResource(R.string.forward_confirm_delay_title),
                        options = listOf(
                            0 to stringResource(R.string.forward_delay_none),
                            10 to stringResource(R.string.forward_delay_seconds, 10),
                            30 to stringResource(R.string.forward_delay_seconds, 30),
                            60 to stringResource(R.string.forward_delay_minutes, 1),
                            120 to stringResource(R.string.forward_delay_minutes, 2)
                        ),
                        selected = confirmDelaySeconds,
                        onSelect = { confirmDelaySeconds = it; savedMessage = null }
                    )
                    HintText(stringResource(R.string.forward_confirm_delay_desc))
                    ChoiceChips(
                        label = stringResource(R.string.forward_min_away_title),
                        options = listOf(
                            0 to stringResource(R.string.forward_away_any),
                            1 to stringResource(R.string.forward_delay_minutes, 1),
                            5 to stringResource(R.string.forward_delay_minutes, 5),
                            15 to stringResource(R.string.forward_delay_minutes, 15)
                        ),
                        selected = minAwayMinutes,
                        onSelect = { minAwayMinutes = it; savedMessage = null }
                    )
                    HintText(stringResource(R.string.forward_min_away_desc))
                }
            }

            SectionCard(title = stringResource(R.string.forward_rule_priority_title)) {
                val options = listOf(
                    null to R.string.forward_rule_priority_any,
                    Priority.NORMAL to R.string.forward_rule_priority_normal,
                    Priority.HIGH to R.string.forward_rule_priority_high
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    options.forEachIndexed { idx, (priority, labelRes) ->
                        SegmentedButton(
                            shape = SegmentedButtonDefaults.itemShape(
                                index = idx,
                                count = options.size
                            ),
                            selected = minPriority == priority,
                            onClick = {
                                minPriority = priority
                                savedMessage = null
                            }
                        ) {
                            Text(
                                text = stringResource(labelRes),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            if (BuildConfig.SMS_BROADCAST_ENABLED) {
                SectionCard {
                    HintText(stringResource(R.string.forward_sms_hint))
                    OutlinedButton(
                        onClick = {
                            smsPermissionLauncher.launch(
                                arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_PHONE_STATE)
                            )
                        },
                        enabled = !smsGranted,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            stringResource(
                                if (smsGranted) R.string.forward_sms_granted else R.string.forward_sms_grant
                            )
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        val saved = onSave(draftConfig)
                        savedMessage = resources.getString(
                            if (saved) R.string.forward_saved else R.string.forward_save_failed
                        )
                    },
                    enabled = canSave,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 50.dp)
                        .testTag("forward_save_button")
                ) {
                    Text(stringResource(R.string.forward_save))
                }
                savedMessage?.let { HintText(it, color = MaterialTheme.colorScheme.primary) }
                HintText(
                    text = stringResource(R.string.forward_rom_hint),
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
        }
    }

    if (showRiskDialog) {
        AlertDialog(
            onDismissRequest = { showRiskDialog = false },
            title = { Text(stringResource(R.string.forward_risk_title)) },
            text = { Text(stringResource(R.string.forward_risk_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRiskDialog = false
                        onSave(config.copy(enabled = true, riskAcknowledged = true))
                    }
                ) { Text(stringResource(R.string.forward_risk_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showRiskDialog = false }) {
                    Text(stringResource(R.string.forward_risk_cancel))
                }
            }
        )
    }
}

@Composable
private fun ForwardTargetEditor(
    label: String,
    selected: Boolean,
    onSelectedChange: (Boolean) -> Unit,
    targetType: ForwardTargetType,
    testAction: ForwardTestAction,
    onTest: (ForwardTargetType) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        CheckboxRow(
            text = label,
            checked = selected,
            onCheckedChange = onSelectedChange,
            modifier = Modifier.weight(1f)
        )
        if (selected) {
            TextButton(
                onClick = { onTest(targetType) },
                enabled = testAction != ForwardTestAction.UNAVAILABLE,
                modifier = Modifier.testTag("forward_test_${targetType.name.lowercase()}")
            ) {
                Text(
                    stringResource(
                        if (testAction == ForwardTestAction.SAVE_THEN_TEST) {
                            R.string.forward_save_and_test_push
                        } else {
                            R.string.forward_test_push
                        }
                    )
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChoiceChips(
    label: String,
    options: List<Pair<Int, String>>,
    selected: Int,
    onSelect: (Int) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(text = label, style = MaterialTheme.typography.bodyLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (value, text) ->
                FilterChip(
                    selected = value == selected,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelect(value)
                    },
                    label = { Text(text) }
                )
            }
        }
    }
}

@Composable
private fun CheckboxRow(
    text: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(MaterialTheme.shapes.small)
            .toggleable(
                value = checked,
                role = Role.Checkbox,
                onValueChange = { next ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onCheckedChange(next)
                }
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(
            text = text,
            modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp),
            style = MaterialTheme.typography.bodyLarge
        )
    }
}

@Composable
private fun ForwardTargetType.label(): String = stringResource(
    when (this) {
        ForwardTargetType.BARK -> R.string.forward_target_bark
        ForwardTargetType.WEBHOOK -> R.string.forward_target_webhook
        ForwardTargetType.TELEGRAM -> R.string.forward_target_telegram
    }
)

private fun Set<ForwardTargetType>.toggle(
    type: ForwardTargetType,
    selected: Boolean
): Set<ForwardTargetType> = if (selected) this + type else this - type

private fun hasSmsPermissions(context: android.content.Context): Boolean =
    BuildConfig.SMS_BROADCAST_ENABLED && listOf(
        Manifest.permission.RECEIVE_SMS,
        Manifest.permission.READ_PHONE_STATE
    ).all {
        context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }
