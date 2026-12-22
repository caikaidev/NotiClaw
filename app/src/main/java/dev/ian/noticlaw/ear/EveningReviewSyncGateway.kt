package dev.ian.noticlaw.ear

import dev.ian.noticlaw.domain.ear.EveningReviewBundle

sealed interface EveningReviewSyncResult {
    data class Synced(val uploadedCount: Int) : EveningReviewSyncResult
    data object NotConfigured : EveningReviewSyncResult
    data class Failed(val reason: String) : EveningReviewSyncResult
}

/**
 * Reserved synchronization contract for pushing daily headphone learning sentences
 * to an external evening review service (e.g. corpus-sync / VocalLab) once enabled.
 * Default implementation performs zero network I/O.
 */
interface EveningReviewSyncGateway {
    val isConfigured: Boolean
    suspend fun pushDailyReview(bundle: EveningReviewBundle): EveningReviewSyncResult
}

object NoOpEveningReviewSyncGateway : EveningReviewSyncGateway {
    override val isConfigured: Boolean = false
    override suspend fun pushDailyReview(bundle: EveningReviewBundle): EveningReviewSyncResult =
        EveningReviewSyncResult.NotConfigured
}
