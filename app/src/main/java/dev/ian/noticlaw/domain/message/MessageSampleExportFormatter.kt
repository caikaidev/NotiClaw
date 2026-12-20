package dev.ian.noticlaw.domain.message

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class MessageSample(
    val id: Long,
    val source: String,
    val packageName: String,
    val appName: String?,
    val sender: String?,
    val title: String?,
    val body: String,
    val labels: List<MessageLabel>,
    val chargeAmount: String?,
    val chargeMerchant: String?,
    val simSlot: Int?,
    val postedAt: Long
)

enum class MessageExportFormat(val mimeType: String, val extension: String) {
    JSON("application/json", "json"),
    CSV("text/csv", "csv")
}

/** Formats collected samples for local export, applying [RedactionOptions] first. */
object MessageSampleExportFormatter {
    private val CSV_HEADER = listOf(
        "id", "source", "package", "app", "sender", "title", "body", "labels",
        "charge_amount", "charge_merchant", "sim_slot", "posted_at"
    )

    fun format(
        samples: List<MessageSample>,
        format: MessageExportFormat,
        options: RedactionOptions
    ): String = when (format) {
        MessageExportFormat.JSON -> toJson(samples, options)
        MessageExportFormat.CSV -> toCsv(samples, options)
    }

    fun toJson(samples: List<MessageSample>, options: RedactionOptions): String {
        val array = JSONArray()
        samples.forEach { sample ->
            val redacted = redact(sample, options)
            array.put(
                JSONObject()
                    .put("id", redacted.id)
                    .put("source", redacted.source)
                    .put("package", redacted.packageName)
                    .put("app", redacted.appName ?: JSONObject.NULL)
                    .put("sender", redacted.sender ?: JSONObject.NULL)
                    .put("title", redacted.title ?: JSONObject.NULL)
                    .put("body", redacted.body)
                    .put("labels", JSONArray(redacted.labels.map { it.code }))
                    .put("charge_amount", redacted.chargeAmount ?: JSONObject.NULL)
                    .put("charge_merchant", redacted.chargeMerchant ?: JSONObject.NULL)
                    .put("sim_slot", redacted.simSlot ?: JSONObject.NULL)
                    .put("posted_at", isoUtc(redacted.postedAt))
            )
        }
        return JSONObject()
            .put("schema", "noticlaw.message_samples.v1")
            .put(
                "redaction",
                JSONObject()
                    .put("phone_numbers", options.maskPhoneNumbers)
                    .put("verification_codes", options.maskVerificationCodes)
                    .put("amounts", options.maskAmounts)
            )
            .put("count", samples.size)
            .put("samples", array)
            .toString(2)
    }

    fun toCsv(samples: List<MessageSample>, options: RedactionOptions): String = buildString {
        // BOM so spreadsheet apps detect UTF-8 and show Chinese text correctly.
        append('\uFEFF')
        append(CSV_HEADER.joinToString(",")).append("\r\n")
        samples.forEach { sample ->
            val r = redact(sample, options)
            append(
                listOf(
                    r.id.toString(), r.source, r.packageName, r.appName, r.sender, r.title, r.body,
                    MessageLabel.encode(r.labels), r.chargeAmount, r.chargeMerchant,
                    r.simSlot?.toString(), isoUtc(r.postedAt)
                ).joinToString(",") { escapeCsv(it.orEmpty()) }
            ).append("\r\n")
        }
    }

    fun redact(sample: MessageSample, options: RedactionOptions): MessageSample = sample.copy(
        sender = MessageRedactor.redactSender(sample.sender, options),
        title = sample.title?.let { MessageRedactor.redact(it, options) },
        body = MessageRedactor.redact(sample.body, options),
        chargeAmount = if (options.maskAmounts) sample.chargeAmount?.let { "**.**" } else sample.chargeAmount
    )

    internal fun escapeCsv(value: String): String {
        // Leading formula characters are neutralized so spreadsheets do not evaluate them.
        val safe = if (value.firstOrNull() in setOf('=', '+', '-', '@')) "'$value" else value
        return if (safe.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            "\"" + safe.replace("\"", "\"\"") + "\""
        } else {
            safe
        }
    }

    private fun isoUtc(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date(millis))
}
