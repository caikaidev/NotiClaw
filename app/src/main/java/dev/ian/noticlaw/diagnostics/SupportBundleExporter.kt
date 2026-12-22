package dev.ian.noticlaw.diagnostics

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.JsonWriter
import androidx.room.withTransaction
import dev.ian.noticlaw.BuildConfig
import dev.ian.noticlaw.ai.local.ModelManager
import dev.ian.noticlaw.ai.local.LiteRtEngine
import dev.ian.noticlaw.data.local.AuditLogEntity
import dev.ian.noticlaw.data.local.NotiClawDatabase
import dev.ian.noticlaw.data.local.RawNotificationEntity
import dev.ian.noticlaw.diagnostics.SupportBundleFormat.csvRow
import dev.ian.noticlaw.domain.rules.RuleRepository
import dev.ian.noticlaw.ear.EarPipelineTrace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.BufferedOutputStream
import java.io.File
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class SupportBundleSummary(
    val rawNotificationCount: Int,
    val auditLogCount: Int,
    val diagnosticFileCount: Int
)

class SupportBundleExporter(
    private val context: Context,
    private val database: NotiClawDatabase,
    private val ruleRepository: RuleRepository,
    private val modelManager: ModelManager,
    private val modelEngine: LiteRtEngine,
    /** Ear briefing settings without device names or message content. */
    private val earConfigSummary: () -> Map<String, String> = { emptyMap() },
    private val earStageCounts: () -> Map<String, Int> = EarPipelineTrace::snapshot
) {
    suspend fun export(destination: Uri): SupportBundleSummary = withContext(Dispatchers.IO) {
        Timber.i("event=support_bundle_export_started destinationScheme=%s", destination.scheme)

        val snapshot = database.withTransaction {
            SupportSnapshot(
                rawNotifications = database.rawNotificationDao().getAllForExport(),
                auditLogs = database.auditLogDao().getAllForExport()
            )
        }
        val diagnosticFiles = diagnosticFiles()
        val summary = SupportBundleSummary(
            rawNotificationCount = snapshot.rawNotifications.size,
            auditLogCount = snapshot.auditLogs.size,
            diagnosticFileCount = diagnosticFiles.size
        )
        val output = requireNotNull(context.contentResolver.openOutputStream(destination, "w")) {
            "Unable to open the selected destination."
        }

        output.use { stream ->
            ZipOutputStream(BufferedOutputStream(stream)).use { zip ->
                writeTextEntry(zip, "manifest.json", buildManifest(snapshot, diagnosticFiles))
                writeTextEntry(zip, "README.txt", SUPPORT_BUNDLE_README)
                writeRawNotificationsCsv(zip, snapshot.rawNotifications)
                writeNotificationSnapshots(zip, snapshot.rawNotifications)
                writeAuditLogsCsv(zip, snapshot.auditLogs)
                diagnosticFiles.forEach { file ->
                    zip.putNextEntry(ZipEntry("diagnostics/${file.name}"))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }

        Timber.i(
            "event=support_bundle_export_completed rawCount=%d auditCount=%d diagnosticFiles=%d",
            summary.rawNotificationCount,
            summary.auditLogCount,
            summary.diagnosticFileCount
        )
        summary
    }

    private fun buildManifest(
        snapshot: SupportSnapshot,
        diagnosticFiles: List<File>
    ): String {
        val output = StringWriter()
        val model = modelManager.activeModel()
        val configuration = ruleRepository.configuration.value
        val processExits = historicalProcessExits()
        JsonWriter(output).use { writer ->
            writer.setIndent("  ")
            writer.beginObject()
            writer.name("formatVersion").value(1)
            writer.name("generatedAt").value(formatTimestamp(System.currentTimeMillis()))
            writer.name("app").beginObject()
            writer.name("applicationId").value(BuildConfig.APPLICATION_ID)
            writer.name("versionName").value(BuildConfig.VERSION_NAME)
            writer.name("versionCode").value(BuildConfig.VERSION_CODE.toLong())
            writer.name("debug").value(BuildConfig.DEBUG)
            writer.endObject()
            writer.name("device").beginObject()
            writer.name("manufacturer").value(Build.MANUFACTURER)
            writer.name("model").value(Build.MODEL)
            writer.name("sdk").value(Build.VERSION.SDK_INT.toLong())
            writer.name("release").value(Build.VERSION.RELEASE)
            writer.name("locale").value(Locale.getDefault().toLanguageTag())
            writer.name("timeZone").value(TimeZone.getDefault().id)
            writer.endObject()
            writer.name("capture").beginObject()
            writer.name("rawNotificationCount").value(snapshot.rawNotifications.size.toLong())
            writer.name("auditLogCount").value(snapshot.auditLogs.size.toLong())
            writer.name("earliestPostedAt").value(
                snapshot.rawNotifications.minOfOrNull(RawNotificationEntity::timestamp)
                    ?.let(::formatTimestamp)
            )
            writer.name("latestPostedAt").value(
                snapshot.rawNotifications.maxOfOrNull(RawNotificationEntity::timestamp)
                    ?.let(::formatTimestamp)
            )
            writer.endObject()
            writer.name("configuration").beginObject()
            writer.name("monitoredPackages").beginArray()
            configuration.monitoredPackages.sorted().forEach(writer::value)
            writer.endArray()
            writer.name("semanticRules").beginObject()
            configuration.semanticRules.toSortedMap().forEach { (packageName, rule) ->
                writer.name(packageName).value(rule)
            }
            writer.endObject()
            writer.endObject()
            writer.name("localModel").beginObject()
            writer.name("available").value(model != null)
            writer.name("displayName").value(model?.displayName)
            writer.name("fileName").value(model?.file?.name)
            writer.name("sizeBytes").value(model?.sizeBytes)
            writer.name("sha256").value(model?.sha256)
            writer.name("activeBackend").value(modelEngine.activeBackendName)
            writer.name("backendFallbackReason").value(modelEngine.backendFallbackReason)
            writer.endObject()
            writer.name("earBriefing").beginObject()
            writer.name("config").beginObject()
            earConfigSummary().toSortedMap().forEach { (key, value) -> writer.name(key).value(value) }
            writer.endObject()
            writer.name("stageCountsSinceProcessStart").beginObject()
            earStageCounts().toSortedMap().forEach { (key, value) -> writer.name(key).value(value.toLong()) }
            writer.endObject()
            writer.endObject()
            writer.name("diagnosticFiles").beginArray()
            diagnosticFiles.forEach { file ->
                writer.beginObject()
                writer.name("name").value(file.name)
                writer.name("sizeBytes").value(file.length())
                writer.name("lastModified").value(formatTimestamp(file.lastModified()))
                writer.endObject()
            }
            writer.endArray()
            writer.name("historicalProcessExits").beginArray()
            processExits.forEach { exit ->
                writer.beginObject()
                writer.name("timestamp").value(formatTimestamp(exit.timestamp))
                writer.name("processName").value(exit.processName)
                writer.name("pid").value(exit.pid.toLong())
                writer.name("reason").value(exit.reason.toLong())
                writer.name("status").value(exit.status.toLong())
                writer.name("importance").value(exit.importance.toLong())
                writer.name("pssKb").value(exit.pssKb)
                writer.name("rssKb").value(exit.rssKb)
                writer.name("description").value(exit.description)
                writer.endObject()
            }
            writer.endArray()
            writer.endObject()
        }
        return output.toString()
    }

    private fun writeRawNotificationsCsv(
        zip: ZipOutputStream,
        rows: List<RawNotificationEntity>
    ) {
        zip.putNextEntry(ZipEntry("raw_notifications.csv"))
        zip.writeUtf8(
            csvRow(
                "id",
                "notificationKey",
                "packageName",
                "appName",
                "title",
                "content",
                "observationStatus",
                "observationReasons",
                "postedAtEpochMs",
                "postedAtIso",
                "capturedAtEpochMs",
                "capturedAtIso"
            )
        )
        rows.forEach { row ->
            zip.writeUtf8(
                csvRow(
                    row.id,
                    row.notificationKey,
                    row.packageName,
                    row.appName,
                    row.title,
                    row.content,
                    row.observationStatus,
                    row.observationReasons,
                    row.timestamp,
                    formatTimestamp(row.timestamp),
                    row.capturedAt,
                    row.capturedAt?.let(::formatTimestamp)
                )
            )
        }
        zip.closeEntry()
    }

    private fun writeNotificationSnapshots(
        zip: ZipOutputStream,
        rows: List<RawNotificationEntity>
    ) {
        zip.putNextEntry(ZipEntry("normalized_notifications.jsonl"))
        rows.forEach { row ->
            row.normalizedPayload?.let {
                zip.writeUtf8(
                    """{"rawNotificationId":${row.id},"notification":$it}""" + "\n"
                )
            }
        }
        zip.closeEntry()
    }

    private fun writeAuditLogsCsv(zip: ZipOutputStream, rows: List<AuditLogEntity>) {
        zip.putNextEntry(ZipEntry("audit_log.csv"))
        zip.writeUtf8(
            csvRow(
                "id",
                "notificationKey",
                "rawNotificationId",
                "packageName",
                "title",
                "text",
                "pluginName",
                "requestBody",
                "responseBody",
                "verdict",
                "requestedAction",
                "actionTaken",
                "observationStatus",
                "decisionSource",
                "confidence",
                "reason",
                "fallbackReason",
                "postedAtEpochMs",
                "postedAtIso",
                "processingStartedAtEpochMs",
                "processingStartedAtIso",
                "processingDurationMillis",
                "modelDurationMillis",
                "pluginTrace"
            )
        )
        rows.forEach { row ->
            zip.writeUtf8(
                csvRow(
                    row.id,
                    row.notificationKey,
                    row.rawNotificationId,
                    row.packageName,
                    row.title,
                    row.text,
                    row.pluginName,
                    row.requestBody,
                    row.responseBody,
                    row.verdict,
                    row.requestedAction,
                    row.actionTaken,
                    row.observationStatus,
                    row.decisionSource,
                    row.confidence,
                    row.reason,
                    row.fallbackReason,
                    row.timestamp,
                    formatTimestamp(row.timestamp),
                    row.processingStartedAt,
                    row.processingStartedAt?.let(::formatTimestamp),
                    row.processingDurationMillis,
                    row.modelDurationMillis,
                    row.pluginTrace
                )
            )
        }
        zip.closeEntry()
    }

    private fun diagnosticFiles(): List<File> =
        File(context.filesDir, DiagnosticFileTree.DIRECTORY_NAME)
            .listFiles()
            .orEmpty()
            .filter { it.isFile }
            .sortedBy { it.name }

    private fun historicalProcessExits(): List<ProcessExitRecord> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return emptyList()
        }
        val activityManager = context.getSystemService(ActivityManager::class.java)
        return activityManager.getHistoricalProcessExitReasons(null, 0, 20).map { exit ->
            ProcessExitRecord(
                timestamp = exit.timestamp,
                processName = exit.processName,
                pid = exit.pid,
                reason = exit.reason,
                status = exit.status,
                importance = exit.importance,
                pssKb = exit.pss,
                rssKb = exit.rss,
                description = exit.description
            )
        }
    }

    private fun writeTextEntry(zip: ZipOutputStream, name: String, content: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.writeUtf8(content)
        zip.closeEntry()
    }

    private fun ZipOutputStream.writeUtf8(value: String) {
        write(value.toByteArray(Charsets.UTF_8))
    }

    private fun formatTimestamp(timestamp: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date(timestamp))

    private data class SupportSnapshot(
        val rawNotifications: List<RawNotificationEntity>,
        val auditLogs: List<AuditLogEntity>
    )

    private data class ProcessExitRecord(
        val timestamp: Long,
        val processName: String,
        val pid: Int,
        val reason: Int,
        val status: Int,
        val importance: Int,
        val pssKb: Long,
        val rssKb: Long,
        val description: String?
    )

    private companion object {
        val SUPPORT_BUNDLE_README = """
            NotiClaw development support bundle

            manifest.json
              App, device, model, rules, capture range, file inventory, and recent process exits.
            raw_notifications.csv
              One row per intercepted notification with display content and observation status.
            normalized_notifications.jsonl
              Full normalized pipeline input, wrapped with rawNotificationId, one JSON object per line.
            audit_log.csv
              Decisions, actions, fallbacks, and end-to-end processing durations.
            diagnostics/*.log
              Rolling process lifecycle, failure stack traces, and correlated stage events.

            Correlate entries with notificationKey/key. Times in exported tables and JSON are UTC.
            This development bundle can contain complete notification content.
        """.trimIndent()
    }
}
