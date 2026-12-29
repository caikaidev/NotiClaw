package dev.ian.noticlaw.ear

import android.content.Context
import androidx.core.content.edit
import dev.ian.noticlaw.domain.ear.EarBriefingCandidate
import dev.ian.noticlaw.domain.ear.EarBriefingConfig
import dev.ian.noticlaw.domain.ear.EarLearningBudgetState
import dev.ian.noticlaw.domain.ear.EarLearningQuotaDecision
import dev.ian.noticlaw.domain.ear.EarLearningQuotaPolicy
import dev.ian.noticlaw.domain.ear.EarTemplateClass
import dev.ian.noticlaw.domain.ear.EveningReviewFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.TimeZone

interface EarLearningBudgetTracker {
    val state: StateFlow<EarLearningBudgetState>
    fun evaluate(candidate: EarBriefingCandidate, config: EarBriefingConfig): EarLearningQuotaDecision
    fun recordSpoken(templateClass: EarTemplateClass)
    fun resetTemplateFamiliarity()
}

/**
 * In-memory implementation for unit tests and defaults.
 */
class InMemoryEarLearningBudgetTracker(
    private val clock: () -> Long = System::currentTimeMillis,
    private val timeZone: TimeZone = TimeZone.getDefault()
) : EarLearningBudgetTracker {
    private val _state = MutableStateFlow(
        EarLearningBudgetState(dateKey = EveningReviewFormatter.localDateKey(clock(), timeZone))
    )
    override val state: StateFlow<EarLearningBudgetState> = _state.asStateFlow()

    @Synchronized
    override fun evaluate(
        candidate: EarBriefingCandidate,
        config: EarBriefingConfig
    ): EarLearningQuotaDecision {
        val today = EveningReviewFormatter.localDateKey(clock(), timeZone)
        val decision = EarLearningQuotaPolicy.evaluate(candidate, config, _state.value, today)
        if (decision is EarLearningQuotaDecision.Skip) {
            _state.value = decision.updatedState
        } else {
            _state.value = EarLearningQuotaPolicy.normalizeForDate(_state.value, today)
        }
        return decision
    }

    @Synchronized
    override fun recordSpoken(templateClass: EarTemplateClass) {
        val today = EveningReviewFormatter.localDateKey(clock(), timeZone)
        _state.value = EarLearningQuotaPolicy.recordSpoken(_state.value, today, templateClass)
    }

    @Synchronized
    override fun resetTemplateFamiliarity() {
        _state.value = _state.value.copy(
            templateHeardCounts = emptyMap(),
            templateSeenSinceLastSpoken = emptyMap()
        )
    }
}

/**
 * SharedPreferences-backed tracker persisting today's curated learning count and
 * cross-day template familiarity counters across process restarts. Contains no
 * secrets or notification text.
 */
class EarLearningBudgetStore(
    context: Context,
    private val clock: () -> Long = System::currentTimeMillis,
    private val timeZone: TimeZone = TimeZone.getDefault()
) : EarLearningBudgetTracker {

    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE
    )
    private val _state = MutableStateFlow(load())
    override val state: StateFlow<EarLearningBudgetState> = _state.asStateFlow()

    @Synchronized
    override fun evaluate(
        candidate: EarBriefingCandidate,
        config: EarBriefingConfig
    ): EarLearningQuotaDecision {
        val today = EveningReviewFormatter.localDateKey(clock(), timeZone)
        val current = EarLearningQuotaPolicy.normalizeForDate(_state.value, today)
        val decision = EarLearningQuotaPolicy.evaluate(candidate, config, current, today)
        when (decision) {
            is EarLearningQuotaDecision.Skip -> persist(decision.updatedState)
            is EarLearningQuotaDecision.Allow -> {
                if (current != _state.value) {
                    persist(current)
                }
            }
        }
        return decision
    }

    @Synchronized
    override fun recordSpoken(templateClass: EarTemplateClass) {
        val today = EveningReviewFormatter.localDateKey(clock(), timeZone)
        val updated = EarLearningQuotaPolicy.recordSpoken(_state.value, today, templateClass)
        persist(updated)
    }

    @Synchronized
    override fun resetTemplateFamiliarity() {
        persist(
            _state.value.copy(
                templateHeardCounts = emptyMap(),
                templateSeenSinceLastSpoken = emptyMap()
            )
        )
    }

    private fun load(): EarLearningBudgetState {
        val today = EveningReviewFormatter.localDateKey(clock(), timeZone)
        val storedDate = preferences.getString(KEY_DATE, today) ?: today
        val spokenToday = if (storedDate == today) preferences.getInt(KEY_SPOKEN_TODAY, 0).coerceAtLeast(0) else 0
        val heard = mutableMapOf<EarTemplateClass, Int>()
        val seen = mutableMapOf<EarTemplateClass, Int>()
        for (cls in EarTemplateClass.entries) {
            if (cls == EarTemplateClass.NONE) continue
            val h = preferences.getInt("${KEY_HEARD_PREFIX}${cls.name}", 0).coerceAtLeast(0)
            val s = preferences.getInt("${KEY_SEEN_PREFIX}${cls.name}", 0).coerceAtLeast(0)
            if (h > 0) heard[cls] = h
            if (s > 0) seen[cls] = s
        }
        return EarLearningBudgetState(
            dateKey = today,
            spokenCountToday = spokenToday,
            templateHeardCounts = heard,
            templateSeenSinceLastSpoken = seen
        )
    }

    private fun persist(state: EarLearningBudgetState) {
        preferences.edit {
            putString(KEY_DATE, state.dateKey)
            putInt(KEY_SPOKEN_TODAY, state.spokenCountToday)
            for (cls in EarTemplateClass.entries) {
                if (cls == EarTemplateClass.NONE) continue
                putInt("${KEY_HEARD_PREFIX}${cls.name}", state.templateHeardCounts[cls] ?: 0)
                putInt("${KEY_SEEN_PREFIX}${cls.name}", state.templateSeenSinceLastSpoken[cls] ?: 0)
            }
        }
        _state.value = state
    }

    companion object {
        const val PREFERENCES_NAME = "ear_learning_budget"
        private const val KEY_DATE = "date_key"
        private const val KEY_SPOKEN_TODAY = "spoken_count_today"
        private const val KEY_HEARD_PREFIX = "heard_"
        private const val KEY_SEEN_PREFIX = "seen_"
    }
}
