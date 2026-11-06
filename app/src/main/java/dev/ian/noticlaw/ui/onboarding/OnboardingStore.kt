package dev.ian.noticlaw.ui.onboarding

import android.content.Context
import androidx.core.content.edit

class OnboardingStore(context: Context) {
    private val preferences =
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    val isCompleted: Boolean
        get() = preferences.getBoolean(KEY_COMPLETED, false)

    fun markCompleted() {
        preferences.edit { putBoolean(KEY_COMPLETED, true) }
    }

    fun acknowledged(): Set<PermissionStep> =
        preferences.getStringSet(KEY_ACKNOWLEDGED, emptySet()).orEmpty()
            .mapNotNull { name -> PermissionStep.entries.firstOrNull { it.name == name } }
            .toSet()

    fun setAcknowledged(step: PermissionStep, acknowledged: Boolean) {
        val current = acknowledged().map { it.name }.toMutableSet()
        if (acknowledged) current += step.name else current -= step.name
        preferences.edit { putStringSet(KEY_ACKNOWLEDGED, current) }
    }

    private companion object {
        const val PREFERENCES_NAME = "permission_onboarding"
        const val KEY_COMPLETED = "completed"
        const val KEY_ACKNOWLEDGED = "acknowledged_steps"
    }
}
