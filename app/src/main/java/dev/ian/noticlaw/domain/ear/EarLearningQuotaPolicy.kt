package dev.ian.noticlaw.domain.ear

import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.message.ChargeKind

/**
 * Repetitive notification template classes eligible for familiarity-based frequency decay
 * once the learner has heard them enough times.
 */
enum class EarTemplateClass {
    NONE,
    DELIVERY,
    CHARGE,
    RIDE_TRAVEL,
    SYSTEM_REMINDER
}

enum class EarLearningQuotaRejectReason {
    DAILY_QUOTA_EXCEEDED,
    TEMPLATE_FAMILIARITY_DECAYED
}

data class EarLearningBudgetState(
    val dateKey: String,
    val spokenCountToday: Int = 0,
    val templateHeardCounts: Map<EarTemplateClass, Int> = emptyMap(),
    val templateSeenSinceLastSpoken: Map<EarTemplateClass, Int> = emptyMap()
)

sealed interface EarLearningQuotaDecision {
    data class Allow(
        val templateClass: EarTemplateClass,
        val bypassedQuotaAsImportant: Boolean = false
    ) : EarLearningQuotaDecision

    data class Skip(
        val reason: EarLearningQuotaRejectReason,
        val templateClass: EarTemplateClass,
        val updatedState: EarLearningBudgetState
    ) : EarLearningQuotaDecision
}

/**
 * Pure policy implementing:
 * 1. Daily curated broadcast cap (default 10/day); once exceeded, only important notifications speak.
 * 2. Template-class (delivery / charge / ride / system reminder) familiarity decay so repetitive
 *    notifications speak less frequently as the learner masters them.
 */
object EarLearningQuotaPolicy {

    private val DELIVERY_KEYWORDS = listOf(
        "快递", "快递柜", "菜鸟驿站", "丰巢", "包裹", "签收", "派送", "取件", "顺丰", "中通",
        "圆通", "申通", "韵达", "京东物流", "外卖", "骑手", "送达", "已取餐", "package", "parcel", "delivery"
    )

    private val CHARGE_KEYWORDS = listOf(
        "扣款", "扣费", "消费", "自动续费", "免密支付", "账单", "付款成功", "支出", "还款提醒",
        "charge", "payment", "auto-renewal", "auto-debit"
    )

    private val RIDE_TRAVEL_KEYWORDS = listOf(
        "打车", "网约车", "司机已接单", "行程", "登机", "检票", "车次", "航班", "滴滴", "高德打车"
    )

    private val SYSTEM_REMINDER_KEYWORDS = listOf(
        "系统更新", "版本更新", "打卡提醒", "日程提醒", "签到"
    )

    fun classifyTemplate(candidate: EarBriefingCandidate): EarTemplateClass {
        if (candidate.chargeAlert != null) return EarTemplateClass.CHARGE
        val combined = listOfNotNull(
            candidate.sanitizedTitle,
            candidate.sanitizedText,
            candidate.sanitizedContext
        ).joinToString(" ").lowercase()

        if (DELIVERY_KEYWORDS.any { combined.contains(it) }) return EarTemplateClass.DELIVERY
        if (CHARGE_KEYWORDS.any { combined.contains(it) }) return EarTemplateClass.CHARGE
        if (RIDE_TRAVEL_KEYWORDS.any { combined.contains(it) }) return EarTemplateClass.RIDE_TRAVEL
        if (SYSTEM_REMINDER_KEYWORDS.any { combined.contains(it) }) return EarTemplateClass.SYSTEM_REMINDER
        return EarTemplateClass.NONE
    }

    /**
     * Critical alerts that must always speak regardless of daily quota or template decay.
     */
    fun isUrgentBypass(candidate: EarBriefingCandidate): Boolean {
        val alert = candidate.chargeAlert
        if (alert != null) {
            return alert.kind == ChargeKind.FAILED || alert.kind == ChargeKind.ONGOING
        }
        return candidate.priority == Priority.HIGH
    }

    /**
     * Important items permitted to speak even after the daily curated cap is reached.
     */
    fun isImportantOverQuota(candidate: EarBriefingCandidate): Boolean =
        candidate.priority == Priority.HIGH || candidate.chargeAlert != null

    /**
     * Decay interval (speak 1 out of every N occurrences) based on cumulative heard count.
     */
    fun familiarityIntervalForHeardCount(heardCount: Int): Int = when {
        heardCount < 3 -> 1
        heardCount < 6 -> 2
        heardCount < 11 -> 4
        else -> 8
    }

    fun normalizeForDate(state: EarLearningBudgetState, todayKey: String): EarLearningBudgetState =
        if (state.dateKey == todayKey) {
            state
        } else {
            state.copy(
                dateKey = todayKey,
                spokenCountToday = 0
            )
        }

    fun evaluate(
        candidate: EarBriefingCandidate,
        config: EarBriefingConfig,
        state: EarLearningBudgetState,
        todayKey: String
    ): EarLearningQuotaDecision {
        val normalized = normalizeForDate(state, todayKey)
        val templateClass = classifyTemplate(candidate)

        // 1. Template familiarity decay (applies to routine delivery/charge/ride/system templates).
        if (
            config.learningModeEnabled &&
            config.templateFamiliarityDecayEnabled &&
            templateClass != EarTemplateClass.NONE &&
            !isUrgentBypass(candidate)
        ) {
            val heardCount = normalized.templateHeardCounts[templateClass] ?: 0
            val interval = familiarityIntervalForHeardCount(heardCount)
            if (interval > 1) {
                val seenSinceLast = (normalized.templateSeenSinceLastSpoken[templateClass] ?: 0) + 1
                if (seenSinceLast < interval) {
                    val updatedSeen = normalized.templateSeenSinceLastSpoken + (templateClass to seenSinceLast)
                    return EarLearningQuotaDecision.Skip(
                        reason = EarLearningQuotaRejectReason.TEMPLATE_FAMILIARITY_DECAYED,
                        templateClass = templateClass,
                        updatedState = normalized.copy(templateSeenSinceLastSpoken = updatedSeen)
                    )
                }
            }
        }

        // 2. Daily curated cap (default 10; 0 = unlimited). Over cap -> only important speak.
        val limit = config.dailyQuotaLimit
        if (config.learningModeEnabled && limit > 0 && normalized.spokenCountToday >= limit) {
            if (!isImportantOverQuota(candidate)) {
                return EarLearningQuotaDecision.Skip(
                    reason = EarLearningQuotaRejectReason.DAILY_QUOTA_EXCEEDED,
                    templateClass = templateClass,
                    updatedState = normalized
                )
            }
            return EarLearningQuotaDecision.Allow(
                templateClass = templateClass,
                bypassedQuotaAsImportant = true
            )
        }

        return EarLearningQuotaDecision.Allow(
            templateClass = templateClass,
            bypassedQuotaAsImportant = false
        )
    }

    /**
     * Records a completed spoken broadcast so daily count and template familiarity advance.
     */
    fun recordSpoken(
        state: EarLearningBudgetState,
        todayKey: String,
        templateClass: EarTemplateClass
    ): EarLearningBudgetState {
        val normalized = normalizeForDate(state, todayKey)
        val nextHeard = if (templateClass != EarTemplateClass.NONE) {
            val current = normalized.templateHeardCounts[templateClass] ?: 0
            normalized.templateHeardCounts + (templateClass to (current + 1))
        } else {
            normalized.templateHeardCounts
        }
        val nextSeen = if (templateClass != EarTemplateClass.NONE) {
            normalized.templateSeenSinceLastSpoken + (templateClass to 0)
        } else {
            normalized.templateSeenSinceLastSpoken
        }
        return normalized.copy(
            spokenCountToday = normalized.spokenCountToday + 1,
            templateHeardCounts = nextHeard,
            templateSeenSinceLastSpoken = nextSeen
        )
    }
}
