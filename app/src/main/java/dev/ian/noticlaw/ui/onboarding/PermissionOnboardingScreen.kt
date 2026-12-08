package dev.ian.noticlaw.ui.onboarding

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.ian.noticlaw.R
import dev.ian.noticlaw.ui.components.GroupDivider
import dev.ian.noticlaw.ui.components.Tag
import dev.ian.noticlaw.ui.theme.NotiClawMotion
import kotlinx.coroutines.delay

private const val AUTO_ADVANCE_DELAY_MILLIS = 650L

@Composable
fun PermissionOnboardingScreen(onFinish: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptic = LocalHapticFeedback.current
    val store = remember(context) { OnboardingStore(context.applicationContext) }
    val steps = remember { PermissionGuide.applicableSteps(Build.VERSION.SDK_INT) }
    var granted by remember(context) { mutableStateOf(PermissionStatusReader.granted(context)) }
    var acknowledged by remember(store) { mutableStateOf(store.acknowledged()) }
    var index by rememberSaveable {
        mutableIntStateOf(PermissionGuide.nextPendingIndex(steps, -1, granted, acknowledged))
    }
    var opened by remember { mutableStateOf(emptySet<PermissionStep>()) }
    var notificationPromptShown by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(lifecycleOwner, context) {
        lifecycleOwner.lifecycle.currentStateFlow.collect { state ->
            if (state == Lifecycle.State.RESUMED) {
                granted = PermissionStatusReader.granted(context)
            }
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        granted = PermissionStatusReader.granted(context)
    }

    fun advance() {
        steps.getOrNull(index)?.let { opened = opened - it }
        index = PermissionGuide.nextPendingIndex(steps, index, granted, acknowledged)
    }

    fun request(step: PermissionStep) {
        opened = opened + step
        val usePrompt = step == PermissionStep.POST_NOTIFICATIONS &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !notificationPromptShown
        if (usePrompt) {
            notificationPromptShown = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            SystemSettings.open(context, SystemSettings.intentsFor(context, step))
        }
    }

    fun setAcknowledged(step: PermissionStep, value: Boolean) {
        store.setAcknowledged(step, value)
        acknowledged = store.acknowledged()
    }

    val currentStep = steps.getOrNull(index)
    LaunchedEffect(currentStep, granted) {
        if (currentStep != null && currentStep.detectable &&
            currentStep in granted && currentStep in opened
        ) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            delay(AUTO_ADVANCE_DELAY_MILLIS)
            advance()
        }
    }

    BackHandler(enabled = index > 0) { index -= 1 }

    Scaffold(contentWindowInsets = WindowInsets.safeDrawing) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxSize()
                    .padding(horizontal = 24.dp, vertical = 12.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    StepProgress(
                        total = steps.size,
                        current = index,
                        modifier = Modifier.weight(1f)
                    )
                    if (index < steps.size) {
                        TextButton(
                            onClick = { index = steps.size },
                            modifier = Modifier.testTag("onboarding_skip_button")
                        ) {
                            Text(stringResource(R.string.onboarding_skip))
                        }
                    }
                }

                AnimatedContent(
                    targetState = index,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    transitionSpec = {
                        NotiClawMotion.sharedAxisXTransform(forward = targetState >= initialState)
                    },
                    label = "permission_step"
                ) { page ->
                    val step = steps.getOrNull(page)
                    if (step == null) {
                        FinishPage(
                            steps = steps,
                            granted = granted,
                            acknowledged = acknowledged,
                            onStepClick = { index = steps.indexOf(it) },
                            onFinish = {
                                store.markCompleted()
                                onFinish()
                            }
                        )
                    } else {
                        val satisfied = PermissionGuide.isSatisfied(step, granted, acknowledged)
                        val awaitingConfirmation = !step.detectable && !satisfied && step in opened
                        StepPage(
                            step = step,
                            satisfied = satisfied,
                            primaryLabel = stringResource(
                                when {
                                    satisfied -> R.string.onboarding_continue
                                    awaitingConfirmation -> R.string.onboarding_done_manual
                                    step == PermissionStep.POST_NOTIFICATIONS &&
                                        !notificationPromptShown -> R.string.onboarding_allow
                                    else -> R.string.onboarding_open_settings
                                }
                            ),
                            onPrimary = {
                                when {
                                    satisfied -> advance()
                                    awaitingConfirmation -> {
                                        setAcknowledged(step, true)
                                        advance()
                                    }
                                    else -> request(step)
                                }
                            },
                            secondaryLabel = when {
                                !step.detectable && (satisfied || awaitingConfirmation) ->
                                    stringResource(R.string.onboarding_open_again)
                                !satisfied -> stringResource(R.string.onboarding_not_now)
                                else -> null
                            },
                            onSecondary = {
                                if (!step.detectable && (satisfied || awaitingConfirmation)) {
                                    request(step)
                                } else {
                                    advance()
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StepProgress(total: Int, current: Int, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(total) { i ->
            val isCurrent = i == current
            val color by animateColorAsState(
                targetValue = if (i <= current) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                },
                animationSpec = NotiClawMotion.effectsDefault(),
                label = "segment_color_$i"
            )
            val height by animateDpAsState(
                targetValue = if (isCurrent) 6.dp else 4.dp,
                animationSpec = NotiClawMotion.spatialFast(),
                label = "segment_height_$i"
            )
            Box(
                modifier = Modifier
                    .weight(if (isCurrent) 1.4f else 1f)
                    .height(height)
                    .clip(CircleShape)
                    .background(color)
            )
        }
    }
}

@Composable
private fun StepPage(
    step: PermissionStep,
    satisfied: Boolean,
    primaryLabel: String,
    onPrimary: () -> Unit,
    secondaryLabel: String?,
    onSecondary: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            StepBadge(icon = step.icon(), satisfied = satisfied)
            Spacer(Modifier.height(32.dp))
            if (step.required) {
                Tag(
                    text = stringResource(R.string.onboarding_required),
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            } else {
                Tag(text = stringResource(R.string.onboarding_recommended))
            }
            Spacer(Modifier.height(14.dp))
            Text(
                text = stringResource(step.titleRes),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(step.descriptionRes),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(24.dp))
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Text(
                    text = stringResource(
                        if (satisfied) R.string.onboarding_granted else step.hintRes
                    ),
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (satisfied) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    textAlign = TextAlign.Center
                )
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 16.dp, bottom = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Button(
                onClick = onPrimary,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .testTag("onboarding_primary_button")
            ) {
                Text(primaryLabel)
            }
            Box(modifier = Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                secondaryLabel?.let {
                    TextButton(
                        onClick = onSecondary,
                        modifier = Modifier.testTag("onboarding_secondary_button")
                    ) {
                        Text(it)
                    }
                }
            }
        }
    }
}

@Composable
private fun StepBadge(icon: ImageVector, satisfied: Boolean) {
    val container by animateColorAsState(
        targetValue = if (satisfied) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        animationSpec = NotiClawMotion.effectsDefault(),
        label = "badge_container"
    )
    val content by animateColorAsState(
        targetValue = if (satisfied) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = NotiClawMotion.effectsDefault(),
        label = "badge_content"
    )
    val badgeScale by animateFloatAsState(
        targetValue = if (satisfied) 1.06f else 1f,
        animationSpec = NotiClawMotion.spatialExpressive(),
        label = "badge_scale"
    )
    Surface(
        modifier = Modifier
            .size(116.dp)
            .graphicsLayer {
                scaleX = badgeScale
                scaleY = badgeScale
            },
        shape = CircleShape,
        color = container,
        contentColor = content
    ) {
        AnimatedContent(
            targetState = satisfied,
            transitionSpec = { NotiClawMotion.badgePopTransform() },
            label = "badge_icon"
        ) { done ->
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = if (done) Icons.Default.Check else icon,
                    contentDescription = null,
                    modifier = Modifier.size(48.dp)
                )
            }
        }
    }
}

@Composable
private fun FinishPage(
    steps: List<PermissionStep>,
    granted: Set<PermissionStep>,
    acknowledged: Set<PermissionStep>,
    onStepClick: (PermissionStep) -> Unit,
    onFinish: () -> Unit
) {
    val missingRequired = PermissionGuide.missingRequired(steps, granted, acknowledged)
    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Surface(
                modifier = Modifier.size(84.dp),
                shape = CircleShape,
                color = if (missingRequired) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.primaryContainer
                },
                contentColor = if (missingRequired) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onPrimaryContainer
                }
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (missingRequired) Icons.Default.Warning else Icons.Default.CheckCircle,
                        contentDescription = null,
                        modifier = Modifier.size(44.dp)
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
            Text(
                text = stringResource(
                    if (missingRequired) R.string.onboarding_finish_incomplete_title
                    else R.string.onboarding_finish_title
                ),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(
                    if (missingRequired) R.string.onboarding_finish_incomplete_desc
                    else R.string.onboarding_finish_desc
                ),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(28.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Column(modifier = Modifier.padding(vertical = 4.dp)) {
                    steps.forEachIndexed { idx, step ->
                        if (idx > 0) {
                            GroupDivider()
                        }
                        SummaryRow(
                            step = step,
                            satisfied = PermissionGuide.isSatisfied(step, granted, acknowledged),
                            onClick = { onStepClick(step) }
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.onboarding_finish_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline
            )
        }
        Button(
            onClick = onFinish,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 16.dp, bottom = 24.dp)
                .heightIn(min = 52.dp)
                .testTag("onboarding_finish_button")
        ) {
            Text(stringResource(R.string.onboarding_start))
        }
    }
}

@Composable
private fun SummaryRow(step: PermissionStep, satisfied: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Icon(
            imageVector = step.icon(),
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = if (satisfied) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
        Text(
            text = stringResource(step.titleRes),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge
        )
        if (satisfied) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = stringResource(R.string.onboarding_granted),
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.primary
            )
        } else {
            Text(
                text = stringResource(R.string.onboarding_not_set),
                style = MaterialTheme.typography.labelMedium,
                color = if (step.required) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.outline
                }
            )
        }
    }
}

@Composable
internal fun PermissionStep.icon(): ImageVector = when (this) {
    PermissionStep.NOTIFICATION_ACCESS -> Icons.Default.Notifications
    PermissionStep.POST_NOTIFICATIONS -> Icons.Default.Star
    PermissionStep.BATTERY_OPTIMIZATION -> ImageVector.vectorResource(R.drawable.ic_battery)
    PermissionStep.BACKGROUND_START -> Icons.Default.Refresh
    PermissionStep.LOCK_SCREEN -> Icons.Default.Lock
}

@get:StringRes
internal val PermissionStep.titleRes: Int
    get() = when (this) {
        PermissionStep.NOTIFICATION_ACCESS -> R.string.onboarding_access_title
        PermissionStep.POST_NOTIFICATIONS -> R.string.onboarding_alerts_title
        PermissionStep.BATTERY_OPTIMIZATION -> R.string.onboarding_battery_title
        PermissionStep.BACKGROUND_START -> R.string.onboarding_background_title
        PermissionStep.LOCK_SCREEN -> R.string.onboarding_lock_screen_title
    }

@get:StringRes
private val PermissionStep.descriptionRes: Int
    get() = when (this) {
        PermissionStep.NOTIFICATION_ACCESS -> R.string.onboarding_access_desc
        PermissionStep.POST_NOTIFICATIONS -> R.string.onboarding_alerts_desc
        PermissionStep.BATTERY_OPTIMIZATION -> R.string.onboarding_battery_desc
        PermissionStep.BACKGROUND_START -> R.string.onboarding_background_desc
        PermissionStep.LOCK_SCREEN -> R.string.onboarding_lock_screen_desc
    }

@get:StringRes
private val PermissionStep.hintRes: Int
    get() = when (this) {
        PermissionStep.NOTIFICATION_ACCESS -> R.string.onboarding_access_hint
        PermissionStep.POST_NOTIFICATIONS -> R.string.onboarding_alerts_hint
        PermissionStep.BATTERY_OPTIMIZATION -> R.string.onboarding_battery_hint
        PermissionStep.BACKGROUND_START -> R.string.onboarding_background_hint
        PermissionStep.LOCK_SCREEN -> R.string.onboarding_lock_screen_hint
    }
