package dev.ian.noticlaw.corpus

import android.content.Context
import android.net.Uri
import dev.ian.noticlaw.data.local.MessageSampleEntity
import dev.ian.noticlaw.data.local.NotiClawDatabase
import dev.ian.noticlaw.domain.message.ChargeRules
import dev.ian.noticlaw.domain.message.MessageClassifier
import dev.ian.noticlaw.domain.message.MessageExportFormat
import dev.ian.noticlaw.domain.message.MessageLabel
import dev.ian.noticlaw.domain.message.MessageSample
import dev.ian.noticlaw.domain.message.MessageSampleExportFormatter
import dev.ian.noticlaw.domain.message.RedactionOptions
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.notification.ObservationStatus
import dev.ian.noticlaw.forward.ForwardMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Stores labeled notification / SMS samples in the local database and exports them
 * through the Storage Access Framework. Nothing here touches the network.
 */
class MessageSampleRepository(
    private val context: Context,
    database: NotiClawDatabase,
    private val configStore: CorpusConfigStore,
    private val chargeRulesProvider: () -> ChargeRules
) {
    private val dao = database.messageSampleDao()

    fun observeCount(): Flow<Int> = dao.observeCount()

    /** Sample count per label; a sample with several labels counts toward each. */
    fun observeLabelCounts(): Flow<Map<MessageLabel, Int>> = dao.observeLabelCounts().map { rows ->
        val counts = linkedMapOf<MessageLabel, Int>()
        rows.forEach { row ->
            MessageLabel.decode(row.labels).forEach { label ->
                counts[label] = (counts[label] ?: 0) + row.count
            }
        }
        counts
    }

    /** Returns true when a new sample was stored. Unreadable notifications are skipped. */
    suspend fun collect(notification: NormalizedNotification): Boolean = withContext(Dispatchers.IO) {
        if (!configStore.config.value.messageSamplesEnabled) return@withContext false
        if (notification.observation.status in SKIPPED_STATUSES) return@withContext false
        val message = ForwardMessage.from(notification)
        if (message.body.isBlank()) return@withContext false
        val classification = MessageClassifier.classify(message.body, message.sender, chargeRulesProvider())
        val now = System.currentTimeMillis()
        val rowId = dao.insertIgnore(
            MessageSampleEntity(
                fingerprint = message.contentHash,
                source = message.source.name,
                packageName = message.packageName,
                appName = message.appName,
                sender = message.sender,
                title = message.title,
                body = message.body.take(MAX_BODY_CHARS),
                labels = MessageLabel.encode(classification.labels),
                chargeAmount = classification.charge?.amount,
                chargeMerchant = classification.charge?.merchant,
                simSlot = message.simSlot,
                postedAt = message.timestamp,
                collectedAt = now
            )
        )
        if (rowId != -1L) {
            dao.trimTo(MAX_SAMPLES)
            Timber.d("event=message_sample_collected package=%s labels=%d", message.packageName, classification.labels.size)
        }
        rowId != -1L
    }

    suspend fun export(
        destination: Uri,
        format: MessageExportFormat,
        options: RedactionOptions
    ): Int = withContext(Dispatchers.IO) {
        val samples = dao.getAll().map { it.toSample() }
        check(samples.isNotEmpty()) { "No samples to export." }
        val text = MessageSampleExportFormatter.format(samples, format, options)
        requireNotNull(context.contentResolver.openOutputStream(destination, "w")) {
            "Unable to open the selected destination."
        }.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        Timber.i("event=message_samples_exported format=%s count=%d redacted=%s", format, samples.size, options.any)
        samples.size
    }

    suspend fun clear(): Int = withContext(Dispatchers.IO) { dao.clear() }

    fun suggestedFileName(format: MessageExportFormat): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        return "noticlaw-messages-$stamp.${format.extension}"
    }

    private fun MessageSampleEntity.toSample() = MessageSample(
        id = id,
        source = source,
        packageName = packageName,
        appName = appName,
        sender = sender,
        title = title,
        body = body,
        labels = MessageLabel.decode(labels),
        chargeAmount = chargeAmount,
        chargeMerchant = chargeMerchant,
        simSlot = simSlot,
        postedAt = postedAt
    )

    private companion object {
        const val MAX_SAMPLES = 5000
        const val MAX_BODY_CHARS = 2000
        val SKIPPED_STATUSES = setOf(
            ObservationStatus.REDACTED,
            ObservationStatus.STRUCTURE_ONLY,
            ObservationStatus.MEDIA_ONLY,
            ObservationStatus.EMPTY
        )
    }
}
