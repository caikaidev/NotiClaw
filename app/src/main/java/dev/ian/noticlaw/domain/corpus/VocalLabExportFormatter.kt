package dev.ian.noticlaw.domain.corpus

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Formats, validates, and parses VocalLab's exact JSON corpus format:
 * top-level array `[ { englishText, chineseMeaning, titleZh, id?, level?, ipaUs?, ipaUk?, focusHintZh?, chunks? } ]`
 * as well as `{"phrases": [...]}` on import.
 */
object VocalLabExportFormatter {

    /**
     * Validates that [chunks] joined with a single space reproduces [englishText] exactly
     * (including punctuation), per VocalLab's fluency-chunking contract.
     */
    fun validatedChunks(englishText: String, chunks: List<String>): List<String> {
        val target = englishText.trim()
        if (target.isEmpty() || chunks.isEmpty()) return emptyList()
        val normalized = chunks.map(String::trim).filter(String::isNotEmpty)
        if (normalized.size < 2) return emptyList()
        return if (normalized.joinToString(" ") == target) normalized else emptyList()
    }

    /**
     * Builds a VocalLab-validated export plan, applying VocalLab's exact required-field
     * and `englishText` deduplication rules.
     */
    fun buildVocalLabExportPlan(
        items: List<CorpusItem>,
        includeId: Boolean = true,
        includeLevel: Boolean = false
    ): VocalLabExportPlan {
        val phrases = mutableListOf<VocalLabPhrase>()
        val seenEnglish = HashSet<String>()
        var missingEnglish = 0
        var duplicateEnglish = 0

        for (item in items) {
            val english = item.englishText?.trim().orEmpty()
            val chinese = item.text.trim()
            if (english.isEmpty() || chinese.isEmpty()) {
                missingEnglish++
                continue
            }
            if (!seenEnglish.add(english)) {
                duplicateEnglish++
                continue
            }
            val title = item.titleZh.trim()
                .ifEmpty { ChineseCorpusProcessor.deriveShortTitleZh(chinese) }
            val resolvedLevel = if (includeLevel) {
                if (item.vocalLabLevel != VocalLabLevel.IMPORTED) {
                    item.vocalLabLevel
                } else {
                    item.category.defaultVocalLabLevel()
                }
            } else {
                VocalLabLevel.IMPORTED
            }
            phrases += VocalLabPhrase(
                id = if (includeId) corpusPhraseId(item.id) else null,
                titleZh = title,
                englishText = english,
                chineseMeaning = chinese,
                level = resolvedLevel,
                ipaUs = item.ipaUs?.trim()?.takeIf(String::isNotEmpty),
                ipaUk = item.ipaUk?.trim()?.takeIf(String::isNotEmpty),
                focusHintZh = item.focusHintZh?.trim()?.takeIf(String::isNotEmpty),
                chunks = validatedChunks(english, item.chunks)
            )
        }

        return VocalLabExportPlan(
            phrases = phrases,
            missingEnglishCount = missingEnglish,
            duplicateEnglishCount = duplicateEnglish
        )
    }

    /**
     * Formats VocalLab's exact top-level JSON array `[ { ... }, { ... } ]`.
     */
    fun formatVocalLabJson(
        phrases: List<VocalLabPhrase>,
        prettyPrint: Boolean = true
    ): String {
        val indent = if (prettyPrint) "  " else ""
        val sep = if (prettyPrint) "\n" else ""
        val colon = if (prettyPrint) ": " else ":"
        val sb = StringBuilder()
        sb.append("[")
        if (phrases.isNotEmpty()) sb.append(sep)
        phrases.forEachIndexed { index, phrase ->
            val fields = buildList<Pair<String, String>> {
                phrase.id?.takeIf(String::isNotBlank)?.let {
                    add("id" to jsonString(it.trim()))
                }
                add("titleZh" to jsonString(phrase.titleZh.trim()))
                add("englishText" to jsonString(phrase.englishText.trim()))
                add("chineseMeaning" to jsonString(phrase.chineseMeaning.trim()))
                phrase.level.jsonValue?.let {
                    add("level" to jsonString(it))
                }
                phrase.ipaUs?.takeIf(String::isNotBlank)?.let {
                    add("ipaUs" to jsonString(it.trim()))
                }
                phrase.ipaUk?.takeIf(String::isNotBlank)?.let {
                    add("ipaUk" to jsonString(it.trim()))
                }
                phrase.focusHintZh?.takeIf(String::isNotBlank)?.let {
                    add("focusHintZh" to jsonString(it.trim()))
                }
                val validChunks = validatedChunks(phrase.englishText, phrase.chunks)
                if (validChunks.isNotEmpty()) {
                    val chunksArray = validChunks.joinToString(
                        prefix = "[",
                        postfix = "]",
                        separator = if (prettyPrint) ", " else ","
                    ) { jsonString(it) }
                    add("chunks" to chunksArray)
                }
            }

            sb.append(indent).append("{")
            if (prettyPrint) sb.append("\n")
            fields.forEachIndexed { fieldIndex, (key, rawJsonValue) ->
                if (prettyPrint) sb.append("    ")
                sb.append(jsonString(key)).append(colon).append(rawJsonValue)
                if (fieldIndex < fields.lastIndex) sb.append(",")
                if (prettyPrint) sb.append("\n")
            }
            sb.append(indent).append("}")
            if (index < phrases.lastIndex) sb.append(",")
            sb.append(sep)
        }
        sb.append("]")
        if (prettyPrint) sb.append("\n")
        return sb.toString()
    }

    fun formatVocalLabJsonFromItems(
        items: List<CorpusItem>,
        includeId: Boolean = true,
        includeLevel: Boolean = false
    ): String {
        val plan = buildVocalLabExportPlan(
            items = items,
            includeId = includeId,
            includeLevel = includeLevel
        )
        return formatVocalLabJson(plan.phrases)
    }

    /**
     * Parses VocalLab JSON from either a top-level array `[...]` or `{"phrases": [...]}`
     * or a single object `{...}`, stripping `<think>` blocks and markdown code fences.
     */
    fun parseVocalLabJson(rawInput: String): List<VocalLabPhrase> {
        val cleaned = extractJsonPayload(rawInput) ?: return emptyList()
        val array = when {
            cleaned.startsWith("[") -> JSONArray(cleaned)
            cleaned.startsWith("{") -> {
                val obj = JSONObject(cleaned)
                obj.optJSONArray("phrases") ?: JSONArray().put(obj)
            }
            else -> return emptyList()
        }

        val results = mutableListOf<VocalLabPhrase>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val englishText = obj.optString("englishText", "").trim()
            val chineseMeaning = obj.optString("chineseMeaning", "").trim()
            if (englishText.isEmpty() || chineseMeaning.isEmpty()) continue
            val titleZh = obj.optString("titleZh", "").trim()
                .ifEmpty { ChineseCorpusProcessor.deriveShortTitleZh(chineseMeaning) }
            val rawChunks = buildList {
                val chunksArray = obj.optJSONArray("chunks")
                if (chunksArray != null) {
                    for (j in 0 until chunksArray.length()) {
                        val part = chunksArray.optString(j, "").trim()
                        if (part.isNotEmpty()) add(part)
                    }
                }
            }
            results += VocalLabPhrase(
                id = obj.optString("id", "").trim().takeIf(String::isNotEmpty),
                titleZh = titleZh,
                englishText = englishText,
                chineseMeaning = chineseMeaning,
                level = VocalLabLevel.fromJsonValue(obj.optString("level", "")),
                ipaUs = obj.optString("ipaUs", "").trim().takeIf(String::isNotEmpty),
                ipaUk = obj.optString("ipaUk", "").trim().takeIf(String::isNotEmpty),
                focusHintZh = obj.optString("focusHintZh", "").trim().takeIf(String::isNotEmpty),
                chunks = validatedChunks(englishText, rawChunks)
            )
        }
        return results
    }

    /**
     * Builds the prompt for converting collected daily Chinese sentences into
     * VocalLab-importable JSON (compatible with on-device, dev remote, or external AI tools).
     */
    fun buildConversionPrompt(chineseSentences: List<String>): String {
        val numbered = chineseSentences.mapIndexed { idx, sentence ->
            "${idx + 1}. $sentence"
        }.joinToString("\n")
        return """
            请把我日常收集的中文句子转换成地道、适合口语跟读练习的英文语料，并严格输出一个 JSON 数组（不要任何解释文字、不要 <think> 标签）。
            每条对象必须包含以下字段：
            - titleZh：中文小标题（10 字以内，便于列表识别）
            - englishText：自然地道的英文原句
            - chineseMeaning：原样保留对应的中文句子
            - level：按场景从 DAILY / WORK / IELTS / ANCHOR 中选一个
            - ipaUs：整句美式音标（斜杠包裹）
            - ipaUk：整句英式音标（斜杠包裹）
            - focusHintZh：一句中文发音提示（只讲最值得注意的重音、连读或易错音）
            - chunks：意群拆分数组，按顺序用单个空格拼接后必须与 englishText 完全一致（含标点）

            中文语料如下：
            $numbered
        """.trimIndent()
    }

    fun formatCsv(items: List<CorpusItem>): String {
        val sb = StringBuilder()
        sb.append('\uFEFF')
        sb.append(
            csvRow(
                listOf(
                    "id",
                    "titleZh",
                    "englishText",
                    "chineseMeaning",
                    "level",
                    "ipaUs",
                    "ipaUk",
                    "focusHintZh",
                    "chunks",
                    "category",
                    "createdAt"
                )
            )
        )
        items.forEach { item ->
            val validChunks = item.englishText?.let { validatedChunks(it, item.chunks) }.orEmpty()
            sb.append(
                csvRow(
                    listOf(
                        corpusPhraseId(item.id),
                        item.titleZh,
                        item.englishText.orEmpty(),
                        item.text,
                        item.vocalLabLevel.jsonValue.orEmpty(),
                        item.ipaUs.orEmpty(),
                        item.ipaUk.orEmpty(),
                        item.focusHintZh.orEmpty(),
                        validChunks.joinToString(" | "),
                        item.category.code,
                        formatUtcIso(item.createdAt)
                    )
                )
            )
        }
        return sb.toString()
    }

    fun formatPlainText(
        items: List<CorpusItem>,
        groupedByCategory: Boolean = false
    ): String {
        if (!groupedByCategory) {
            return items.joinToString(separator = "\n", postfix = if (items.isEmpty()) "" else "\n") { item ->
                if (!item.englishText.isNullOrBlank()) {
                    "${item.englishText}\t${item.text}"
                } else {
                    item.text
                }
            }
        }
        val grouped = items.groupBy { it.category }
        val sb = StringBuilder()
        CorpusCategory.entries.forEach { category ->
            val groupItems = grouped[category].orEmpty()
            if (groupItems.isNotEmpty()) {
                if (sb.isNotEmpty()) sb.append("\n")
                sb.append("# ").append(category.displayLabelZh)
                    .append(" (").append(category.code).append(", ").append(groupItems.size).append(")\n")
                groupItems.forEach { item ->
                    sb.append(item.text)
                    if (!item.englishText.isNullOrBlank()) {
                        sb.append(" | ").append(item.englishText)
                    }
                    sb.append("\n")
                }
            }
        }
        return sb.toString()
    }

    fun formatReadme(
        plan: VocalLabExportPlan,
        totalItems: Int,
        generatedAtIso: String = currentUtcIso()
    ): String = buildString {
        appendLine("VocalLab Corpus Bundle (generated locally by NotiClaw)")
        appendLine("Target project: https://github.com/caikaidev/VocalLab")
        appendLine("Generated at (UTC): $generatedAtIso")
        appendLine()
        appendLine("Summary")
        appendLine("  VocalLab-ready phrases: ${plan.phrases.size}")
        appendLine("  Skipped (missing englishText): ${plan.missingEnglishCount}")
        appendLine("  Skipped (duplicate englishText): ${plan.duplicateEnglishCount}")
        appendLine("  Total collected Chinese entries: $totalItems")
        appendLine()
        appendLine("Files included")
        appendLine("  vocallab_phrases.json   Direct VocalLab import file (UTF-8 JSON array)")
        appendLine("  corpus.csv              UTF-8 CSV table with both Chinese and VocalLab fields")
        appendLine("  sentences.txt           Collected lines (English + Chinese or raw Chinese)")
        appendLine("  ai_convert_prompt.txt   Ready-to-paste prompt for any Chinese items still missing English")
    }

    fun corpusPhraseId(id: Long): String = String.format(Locale.US, "nc_%04d", id)

    fun encodeChunksJson(chunks: List<String>): String? {
        if (chunks.isEmpty()) return null
        val arr = JSONArray()
        chunks.forEach { arr.put(it) }
        return arr.toString()
    }

    fun decodeChunksJson(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val value = arr.optString(i, "").trim()
                    if (value.isNotEmpty()) add(value)
                }
            }
        }.getOrDefault(emptyList())
    }

    fun formatUtcIso(timestamp: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date(timestamp))

    fun currentUtcIso(): String = formatUtcIso(System.currentTimeMillis())

    private fun extractJsonPayload(raw: String): String? {
        var text = THINK_BLOCK_REGEX.replace(raw, "").trim()
        val fenceMatch = CODE_FENCE_REGEX.find(text)
        if (fenceMatch != null) {
            text = fenceMatch.groupValues[1].trim()
        }
        val arrayStart = text.indexOf('[')
        val objStart = text.indexOf('{')
        val start = when {
            arrayStart >= 0 && objStart >= 0 -> minOf(arrayStart, objStart)
            arrayStart >= 0 -> arrayStart
            objStart >= 0 -> objStart
            else -> return null
        }
        val opener = text[start]
        val closer = if (opener == '[') ']' else '}'
        val end = text.lastIndexOf(closer)
        if (end <= start) return null
        return text.substring(start, end + 1)
    }

    private fun csvRow(values: List<String>): String =
        values.joinToString(separator = ",", postfix = "\n") { raw ->
            val escaped = raw.replace("\"", "\"\"")
            "\"$escaped\""
        }

    private fun jsonString(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append(String.format(Locale.US, "\\u%04x", ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    private val THINK_BLOCK_REGEX = Regex(
        "<think>.*?</think>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val CODE_FENCE_REGEX = Regex(
        "```(?:json)?\\s*([\\s\\S]*?)```",
        setOf(RegexOption.IGNORE_CASE)
    )
}
