package dev.ian.noticlaw.domain.corpus

enum class CorpusCategory(
    val code: String,
    val displayLabelEn: String,
    val displayLabelZh: String
) {
    DAILY_CHAT("daily_chat", "Daily Chat", "日常对话"),
    WORK_OFFICE("work_office", "Work & Office", "职场沟通"),
    NEWS_INFO("news_info", "News & Reading", "资讯阅读"),
    LIFE_SERVICE("life_service", "Life & Service", "生活服务"),
    TECH_LEARNING("tech_learning", "Tech & Study", "科技学习"),
    OTHER("other", "General", "通用语料");

    fun defaultVocalLabLevel(): VocalLabLevel = when (this) {
        WORK_OFFICE -> VocalLabLevel.WORK
        DAILY_CHAT, LIFE_SERVICE -> VocalLabLevel.DAILY
        TECH_LEARNING -> VocalLabLevel.IELTS
        NEWS_INFO -> VocalLabLevel.ANCHOR
        OTHER -> VocalLabLevel.IMPORTED
    }

    companion object {
        fun fromCode(code: String?): CorpusCategory =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) || it.name.equals(code, ignoreCase = true) }
                ?: OTHER
    }
}

/**
 * Matches VocalLab's optional `level` field.
 * [IMPORTED] omits `level` in exported JSON so VocalLab places the phrase in "导入语料".
 */
enum class VocalLabLevel(val jsonValue: String?) {
    IMPORTED(null),
    DAILY("DAILY"),
    WORK("WORK"),
    IELTS("IELTS"),
    ANCHOR("ANCHOR");

    companion object {
        fun fromJsonValue(value: String?): VocalLabLevel {
            if (value.isNullOrBlank()) return IMPORTED
            return entries.firstOrNull { it.jsonValue.equals(value.trim(), ignoreCase = true) }
                ?: IMPORTED
        }
    }
}

enum class CorpusDifficulty(
    val code: String,
    val displayLabelEn: String,
    val displayLabelZh: String
) {
    SHORT("short", "Short (<=15)", "短句（≤15字）"),
    MEDIUM("medium", "Medium (16-40)", "中句（16-40字）"),
    LONG("long", "Long (>40)", "长句（>40字）");

    companion object {
        fun fromCode(code: String?): CorpusDifficulty =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) || it.name.equals(code, ignoreCase = true) }
                ?: MEDIUM
    }
}

enum class CorpusStyle(
    val code: String,
    val displayLabelEn: String,
    val displayLabelZh: String
) {
    STATEMENT("statement", "Statement", "陈述"),
    QUESTION("question", "Question", "疑问"),
    EXCLAMATION("exclamation", "Exclamation", "感叹"),
    DIALOGUE("dialogue", "Dialogue", "对话");

    companion object {
        fun fromCode(code: String?): CorpusStyle =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) || it.name.equals(code, ignoreCase = true) }
                ?: STATEMENT
    }
}

enum class CorpusStatus(val code: String) {
    PENDING("pending"),
    APPROVED("approved"),
    EXCLUDED("excluded");

    companion object {
        fun fromCode(code: String?): CorpusStatus =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) || it.name.equals(code, ignoreCase = true) }
                ?: PENDING
    }
}

enum class CorpusCollectionScope {
    ALL_APPS,
    MONITORED_ONLY
}

enum class CorpusExportFormat(
    val mimeType: String,
    val extension: String
) {
    VOCALLAB_JSON("application/json", "json"),
    VOCALLAB_BUNDLE_ZIP("application/zip", "zip"),
    PLAIN_TEXT("text/plain", "txt"),
    CSV("text/csv", "csv")
}

data class CorpusExtractionOptions(
    val minCjkChars: Int = 4,
    val maxTotalChars: Int = 140,
    val minCjkRatio: Double = 0.35,
    val redactSensitiveData: Boolean = true,
    val skipVerificationCodes: Boolean = true,
    val stripEmoji: Boolean = true
)

data class CorpusCandidate(
    val text: String,
    val titleZh: String,
    val fingerprint: String,
    val category: CorpusCategory,
    val difficulty: CorpusDifficulty,
    val style: CorpusStyle,
    val cjkCharCount: Int,
    val estimatedDurationSec: Double,
    val tags: List<String>,
    val qualityScore: Int,
    val autoApproved: Boolean
)

/**
 * Represents one VocalLab phrase object matching VocalLab's import JSON schema.
 */
data class VocalLabPhrase(
    val id: String? = null,
    val titleZh: String,
    val englishText: String,
    val chineseMeaning: String,
    val level: VocalLabLevel = VocalLabLevel.IMPORTED,
    val ipaUs: String? = null,
    val ipaUk: String? = null,
    val focusHintZh: String? = null,
    val chunks: List<String> = emptyList()
)

data class VocalLabExportPlan(
    val phrases: List<VocalLabPhrase>,
    val missingEnglishCount: Int,
    val duplicateEnglishCount: Int
)

data class CorpusItem(
    val id: Long,
    val text: String,
    val titleZh: String,
    val englishText: String?,
    val vocalLabLevel: VocalLabLevel,
    val ipaUs: String?,
    val ipaUk: String?,
    val focusHintZh: String?,
    val chunks: List<String>,
    val fingerprint: String,
    val category: CorpusCategory,
    val difficulty: CorpusDifficulty,
    val style: CorpusStyle,
    val status: CorpusStatus,
    val cjkCharCount: Int,
    val estimatedDurationSec: Double,
    val tags: List<String>,
    val qualityScore: Int,
    val sourcePackage: String?,
    val sourceAppName: String?,
    val occurrenceCount: Int,
    val createdAt: Long,
    val lastSeenAt: Long,
    val learnedDate: String? = null,
    val keyPhrases: List<String> = emptyList(),
    val learningSource: String? = null
) {
    val isVocalLabReady: Boolean
        get() = status != CorpusStatus.EXCLUDED &&
            !englishText.isNullOrBlank() &&
            text.isNotBlank() &&
            titleZh.isNotBlank()
}

data class CorpusPlanSummary(
    val totalItems: Int,
    val approvedItems: Int,
    val pendingItems: Int,
    val excludedItems: Int,
    val vocalLabReadyItems: Int,
    val needsEnglishItems: Int,
    val totalCjkChars: Int,
    val totalEstimatedDurationSec: Double,
    val categoryCounts: Map<CorpusCategory, Int>,
    val difficultyCounts: Map<CorpusDifficulty, Int>
)
