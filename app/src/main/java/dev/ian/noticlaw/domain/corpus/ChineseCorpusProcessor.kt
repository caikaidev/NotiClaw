package dev.ian.noticlaw.domain.corpus

import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.notification.ObservationStatus
import kotlin.math.roundToInt

/**
 * Extracts, sanitizes, deduplicates, and classifies Chinese utterances from notifications
 * or manual text into VocalLab-ready corpus candidates.
 *
 * Designed to fail open on missing, redacted, media-only, or truncated notifications.
 */
object ChineseCorpusProcessor {

    private val VERIFICATION_CODE_KEYWORDS = listOf(
        "验证码", "校验码", "动态码", "确认码", "安全码", "取件码", "登录码", "激活码", "随机码"
    )

    private val OTP_DIGIT_PATTERN = Regex("""\b\d{4,8}\b""")

    private val SYSTEM_NOISE_PATTERNS = listOf(
        Regex("""^\d+\s*条新消息$"""),
        Regex("""^\[?(图片|表情|语音|视频|文件|链接|位置|动画表情|语音通话|视频通话|红包|转账)]?$"""),
        Regex("""^(正在运行|点击查看|点击打开|查看详情|新消息提醒|已连接|正在下载|下载完成|更新可用)[。！!.…]*$"""),
        Regex("""^\d+\s*个联系人发来\s*\d+\s*条消息$""")
    )

    private val URL_PATTERN = Regex("""https?://\S+|www\.\S+""", RegexOption.IGNORE_CASE)
    private val EMAIL_PATTERN = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
    private val CHINA_MOBILE_PATTERN = Regex("""(?<!\d)(?:\+?86[-\s]?)?1[3-9]\d{9}(?!\d)""")
    private val CHINA_ID_PATTERN = Regex("""(?<!\d)\d{17}[\dXx](?!\d)""")
    private val LONG_DIGITS_PATTERN = Regex("""(?<!\d)\d{10,20}(?!\d)""")
    private val SENDER_PREFIX_PATTERN = Regex("""^[^\s:：]{1,16}\s*[:：]\s*(.+)$""")
    private val NOTIFICATION_COUNT_PREFIX = Regex("""^\[\d+条]\s*""")
    private val MULTI_SPACE_PATTERN = Regex("""[ \t\u00A0]+""")
    private val SENTENCE_SPLIT_PATTERN = Regex("""(?<=[。！？!?；;\n])\s*""")
    private val PUNCTUATION_AND_SPACE = Regex("""[\s\p{P}\p{S}]""")

    private val WORK_KEYWORDS = listOf(
        "会议", "评审", "需求", "项目", "上线", "排期", "日报", "周报", "汇报", "方案",
        "审批", "报销", "合同", "客户", "同事", "老板", "加班", "打卡", "请假", "工单",
        "文档", "接口", "发版", "测试", "复盘", "对齐", "推进", "进度", "任务", "面试"
    )

    private val LIFE_KEYWORDS = listOf(
        "快递", "包裹", "驿站", "签收", "外卖", "骑手", "送达", "订单", "支付", "扣款",
        "账单", "还款", "余额", "入账", "退款", "机票", "高铁", "火车", "航班", "打车",
        "预约", "挂号", "体检", "物业", "水电", "燃气", "话费", "流量", "会员", "到期"
    )

    private val NEWS_KEYWORDS = listOf(
        "报道", "发布", "热搜", "新闻", "最新", "官方", "宣布", "突破", "增长", "下降",
        "市场", "经济", "政策", "全球", "社会", "财经", "评论", "专栏", "深度", "焦点",
        "视频", "直播", "推荐", "文章", "阅读", "精选", "头条", "资讯"
    )

    private val TECH_KEYWORDS = listOf(
        "模型", "算法", "代码", "开源", "架构", "数据库", "前端", "后端", "安卓", "系统",
        "芯片", "人工智能", "语音", "语料", "训练", "推理", "版本", "编程", "教程", "课程",
        "学习", "笔记", "英语", "发音", "口语", "练习", "论文", "实验"
    )

    private val DAILY_CHAT_KEYWORDS = listOf(
        "吃饭", "回家", "周末", "明天", "今天", "晚上", "早上", "午饭", "晚饭", "逛街",
        "电影", "休息", "睡觉", "天气", "下雨", "开心", "哈哈", "谢谢", "没事", "好的",
        "在吗", "方便", "一起", "聚餐", "买菜", "超市", "家里", "朋友", "家人"
    )

    private val QUESTION_MARKERS = listOf(
        "?", "？", "吗", "呢", "怎么", "为什么", "哪里", "哪儿", "多少", "几个", "是不是", "有没有", "能否", "可不可以"
    )

    private val DIALOGUE_MARKERS = listOf(
        "你好", "您好", "谢谢", "麻烦", "请问", "好的", "收到", "没问题", "不好意思", "对不起", "辛苦了", "拜托"
    )

    private val CHAT_PACKAGE_HINTS = listOf(
        "tencent.mm", "tencent.mobileqq", "telegram", "whatsapp", "discord", "mms", "messaging", "sms"
    )
    private val WORK_PACKAGE_HINTS = listOf(
        "dingtalk", "feishu", "lark", "wework", "slack", "teams", "mail", "outlook", "gmail"
    )
    private val NEWS_PACKAGE_HINTS = listOf(
        "zhihu", "weibo", "news", "toutiao", "bili", "xiaohongshu", "xhs", "douyin", "weread", "substack"
    )
    private val LIFE_PACKAGE_HINTS = listOf(
        "meituan", "eleme", "taobao", "jingdong", "jd", "alipay", "eg.android.AlipayGphone",
        "didi", "ctrip", "12306", "sf", "cainiao", "bank"
    )
    private val TECH_PACKAGE_HINTS = listOf(
        "github", "duolingo", "notion", "obsidian", "anki", "coursera", "geekbang"
    )

    fun extractFromNotification(
        notification: NormalizedNotification,
        options: CorpusExtractionOptions = CorpusExtractionOptions()
    ): List<CorpusCandidate> {
        val status = notification.observation.status
        if (
            status == ObservationStatus.REDACTED ||
            status == ObservationStatus.STRUCTURE_ONLY ||
            status == ObservationStatus.MEDIA_ONLY ||
            status == ObservationStatus.EMPTY
        ) {
            return emptyList()
        }

        val rawSegments = buildList {
            notification.messages.forEach { message ->
                message.text?.takeIf(String::isNotBlank)?.let(::add)
            }
            val primaryBody = notification.bigText?.takeIf(String::isNotBlank)
                ?: notification.body?.takeIf(String::isNotBlank)
            primaryBody?.let(::add)
            notification.textLines.filter(String::isNotBlank).forEach(::add)
            val title = notification.displayTitle()
            if (title != null && primaryBody == null && notification.messages.isEmpty()) {
                add(title)
            } else if (title != null && isSubstantiveChineseTitle(title, options)) {
                add(title)
            }
        }

        return extractFromRawText(
            rawSegments = rawSegments,
            packageName = notification.packageName,
            options = options
        )
    }

    fun extractFromRawText(
        rawSegments: List<String>,
        packageName: String? = null,
        options: CorpusExtractionOptions = CorpusExtractionOptions()
    ): List<CorpusCandidate> {
        val seenFingerprints = LinkedHashSet<String>()
        val results = mutableListOf<CorpusCandidate>()

        for (segment in rawSegments) {
            val trimmedSegment = segment.trim()
            if (trimmedSegment.isEmpty()) continue
            if (options.skipVerificationCodes && isVerificationCodeMessage(trimmedSegment)) {
                continue
            }

            val sentences = splitIntoSentences(trimmedSegment, options.maxTotalChars)
            for (rawSentence in sentences) {
                val candidate = analyzeSentence(rawSentence, packageName, options) ?: continue
                if (seenFingerprints.add(candidate.fingerprint)) {
                    results += candidate
                }
            }
        }

        return results
    }

    fun analyzeSingleText(
        text: String,
        packageName: String? = null,
        options: CorpusExtractionOptions = CorpusExtractionOptions()
    ): CorpusCandidate? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        if (options.skipVerificationCodes && isVerificationCodeMessage(trimmed)) return null
        return analyzeSentence(trimmed, packageName, options)
    }

    fun buildFingerprint(text: String): String =
        PUNCTUATION_AND_SPACE.replace(text, "").lowercase()

    fun countCjkChars(text: String): Int = text.count(::isCjkIdeograph)

    fun summarize(items: List<CorpusItem>): CorpusPlanSummary {
        var approved = 0
        var pending = 0
        var excluded = 0
        var vocalLabReady = 0
        var needsEnglish = 0
        var totalCjk = 0
        var totalDuration = 0.0
        val categoryCounts = linkedMapOf<CorpusCategory, Int>()
        val difficultyCounts = linkedMapOf<CorpusDifficulty, Int>()
        val seenEnglish = HashSet<String>()

        for (item in items) {
            when (item.status) {
                CorpusStatus.APPROVED -> approved++
                CorpusStatus.PENDING -> pending++
                CorpusStatus.EXCLUDED -> excluded++
            }
            if (item.status != CorpusStatus.EXCLUDED) {
                totalCjk += item.cjkCharCount
                totalDuration += item.estimatedDurationSec
                categoryCounts[item.category] = (categoryCounts[item.category] ?: 0) + 1
                difficultyCounts[item.difficulty] = (difficultyCounts[item.difficulty] ?: 0) + 1
                val trimmedEnglish = item.englishText?.trim().orEmpty()
                if (trimmedEnglish.isNotEmpty() && item.titleZh.isNotBlank()) {
                    if (seenEnglish.add(trimmedEnglish)) {
                        vocalLabReady++
                    }
                } else {
                    needsEnglish++
                }
            }
        }

        return CorpusPlanSummary(
            totalItems = items.size,
            approvedItems = approved,
            pendingItems = pending,
            excludedItems = excluded,
            vocalLabReadyItems = vocalLabReady,
            needsEnglishItems = needsEnglish,
            totalCjkChars = totalCjk,
            totalEstimatedDurationSec = roundOneDecimal(totalDuration),
            categoryCounts = categoryCounts,
            difficultyCounts = difficultyCounts
        )
    }

    fun deriveShortTitleZh(text: String, maxLength: Int = 10): String {
        val cleaned = text.trim()
            .trimStart('“', '”', '"', '「', '」', '（', '(')
            .split('，', ',', '。', '！', '!', '？', '?', '；', ';', '：', ':')
            .firstOrNull { countCjkChars(it) >= 2 }
            ?.trim()
            ?: text.trim()
        return if (cleaned.length <= maxLength) {
            cleaned
        } else {
            cleaned.take(maxLength)
        }
    }

    private fun analyzeSentence(
        rawSentence: String,
        packageName: String?,
        options: CorpusExtractionOptions
    ): CorpusCandidate? {
        var text = rawSentence.trim()
        text = NOTIFICATION_COUNT_PREFIX.replace(text, "")
        // Strip leading chat sender prefix like "张三: 你好呀" while preserving structured colons.
        SENDER_PREFIX_PATTERN.matchEntire(text)?.let { match ->
            val remainder = match.groupValues[1].trim()
            if (countCjkChars(remainder) >= options.minCjkChars) {
                text = remainder
            }
        }
        if (options.skipVerificationCodes && isVerificationCodeMessage(text)) {
            return null
        }

        var hadRedaction = false
        if (options.redactSensitiveData) {
            val cleaned = redactSensitiveInfo(text)
            hadRedaction = cleaned.redacted
            text = cleaned.text
        }
        if (options.stripEmoji) {
            text = stripEmojisAndControls(text)
        }

        text = normalizeWhitespaceAndPunctuation(text)
        if (text.isEmpty() || text.length > options.maxTotalChars) {
            return null
        }
        if (SYSTEM_NOISE_PATTERNS.any { it.matches(text) }) {
            return null
        }

        val cjkCount = countCjkChars(text)
        if (cjkCount < options.minCjkChars) {
            return null
        }
        val effectiveChars = text.count { !it.isWhitespace() && !isPunctuationChar(it) }
        val cjkRatio = if (effectiveChars > 0) cjkCount.toDouble() / effectiveChars else 0.0
        if (cjkRatio < options.minCjkRatio) {
            return null
        }

        val fingerprint = buildFingerprint(text)
        if (fingerprint.length < options.minCjkChars) {
            return null
        }

        val category = classifyCategory(text, packageName)
        val difficulty = classifyDifficulty(cjkCount)
        val style = classifyStyle(text)
        val durationSec = estimateDurationSeconds(text, cjkCount)
        val tags = buildTags(category, difficulty, style, cjkCount)
        val qualityScore = computeQualityScore(
            text = text,
            cjkCount = cjkCount,
            cjkRatio = cjkRatio,
            hadRedaction = hadRedaction
        )

        return CorpusCandidate(
            text = text,
            titleZh = deriveShortTitleZh(text),
            fingerprint = fingerprint,
            category = category,
            difficulty = difficulty,
            style = style,
            cjkCharCount = cjkCount,
            estimatedDurationSec = durationSec,
            tags = tags,
            qualityScore = qualityScore,
            autoApproved = qualityScore >= 75 && !hadRedaction
        )
    }

    private fun isSubstantiveChineseTitle(title: String, options: CorpusExtractionOptions): Boolean {
        val cjkCount = countCjkChars(title)
        // Skip short sender names or app names as standalone titles; keep news/headline titles.
        return cjkCount >= maxOf(8, options.minCjkChars)
    }

    private fun isVerificationCodeMessage(text: String): Boolean {
        val hasKeyword = VERIFICATION_CODE_KEYWORDS.any { text.contains(it) }
        return hasKeyword && OTP_DIGIT_PATTERN.containsMatchIn(text)
    }

    private fun splitIntoSentences(text: String, maxTotalChars: Int): List<String> {
        val lines = text.split('\n', '\r')
            .map(String::trim)
            .filter(String::isNotEmpty)
        val sentences = mutableListOf<String>()
        for (line in lines) {
            if (line.length <= maxTotalChars) {
                val parts = SENTENCE_SPLIT_PATTERN.split(line)
                    .map(String::trim)
                    .filter(String::isNotEmpty)
                if (parts.isEmpty()) {
                    sentences += line
                } else {
                    sentences.addAll(mergeShortFragments(parts, maxTotalChars))
                }
            } else {
                val parts = SENTENCE_SPLIT_PATTERN.split(line)
                    .map(String::trim)
                    .filter(String::isNotEmpty)
                for (part in parts) {
                    if (part.length <= maxTotalChars) {
                        sentences += part
                    } else {
                        // Split overlong sentences along Chinese commas so vocal segments stay natural.
                        val clauses = part.split('，', ',').map(String::trim).filter(String::isNotEmpty)
                        sentences.addAll(mergeShortFragments(clauses, maxTotalChars, joiner = "，"))
                    }
                }
            }
        }
        return sentences
    }

    private fun mergeShortFragments(
        parts: List<String>,
        maxChars: Int,
        joiner: String = ""
    ): List<String> {
        if (parts.size <= 1) return parts
        val merged = mutableListOf<String>()
        val buffer = StringBuilder()
        for (part in parts) {
            if (buffer.isEmpty()) {
                buffer.append(part)
            } else if (countCjkChars(buffer.toString()) < 8 && buffer.length + joiner.length + part.length <= maxChars) {
                buffer.append(joiner).append(part)
            } else {
                merged += buffer.toString()
                buffer.setLength(0)
                buffer.append(part)
            }
        }
        if (buffer.isNotEmpty()) {
            merged += buffer.toString()
        }
        return merged
    }

    private data class RedactionResult(val text: String, val redacted: Boolean)

    private fun redactSensitiveInfo(input: String): RedactionResult {
        var result = input
        var redacted = false

        fun applyRegex(pattern: Regex, replacement: String) {
            if (pattern.containsMatchIn(result)) {
                redacted = true
                result = pattern.replace(result, replacement)
            }
        }

        applyRegex(URL_PATTERN, "")
        applyRegex(EMAIL_PATTERN, "")
        applyRegex(CHINA_ID_PATTERN, "")
        applyRegex(CHINA_MOBILE_PATTERN, "")
        applyRegex(LONG_DIGITS_PATTERN, "")

        return RedactionResult(result, redacted)
    }

    private fun stripEmojisAndControls(input: String): String {
        val out = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            val cp = input.codePointAt(i)
            val charCount = Character.charCount(cp)
            val isEmojiOrSymbol =
                cp in 0x1F000..0x1FAFF ||
                    cp in 0x2600..0x27BF ||
                    cp == 0xFE0F ||
                    cp == 0x200D ||
                    cp == 0x200B ||
                    cp == 0xFEFF
            if (!isEmojiOrSymbol && !Character.isISOControl(cp)) {
                out.appendCodePoint(cp)
            }
            i += charCount
        }
        return out.toString()
    }

    private fun normalizeWhitespaceAndPunctuation(input: String): String {
        return MULTI_SPACE_PATTERN.replace(input, " ")
            .trim()
            .trimStart('，', ',', '、', '：', ':', ';', '；', '-', '—', '·')
            .trim()
    }

    private fun classifyCategory(text: String, packageName: String?): CorpusCategory {
        val scores = linkedMapOf(
            CorpusCategory.WORK_OFFICE to keywordScore(text, WORK_KEYWORDS),
            CorpusCategory.LIFE_SERVICE to keywordScore(text, LIFE_KEYWORDS),
            CorpusCategory.NEWS_INFO to keywordScore(text, NEWS_KEYWORDS),
            CorpusCategory.TECH_LEARNING to keywordScore(text, TECH_KEYWORDS),
            CorpusCategory.DAILY_CHAT to keywordScore(text, DAILY_CHAT_KEYWORDS)
        )

        val pkg = packageName?.lowercase().orEmpty()
        if (pkg.isNotEmpty()) {
            when {
                WORK_PACKAGE_HINTS.any { pkg.contains(it) } ->
                    scores[CorpusCategory.WORK_OFFICE] = (scores[CorpusCategory.WORK_OFFICE] ?: 0) + 1
                LIFE_PACKAGE_HINTS.any { pkg.contains(it) } ->
                    scores[CorpusCategory.LIFE_SERVICE] = (scores[CorpusCategory.LIFE_SERVICE] ?: 0) + 1
                NEWS_PACKAGE_HINTS.any { pkg.contains(it) } ->
                    scores[CorpusCategory.NEWS_INFO] = (scores[CorpusCategory.NEWS_INFO] ?: 0) + 1
                TECH_PACKAGE_HINTS.any { pkg.contains(it) } ->
                    scores[CorpusCategory.TECH_LEARNING] = (scores[CorpusCategory.TECH_LEARNING] ?: 0) + 1
                CHAT_PACKAGE_HINTS.any { pkg.contains(it) } ->
                    scores[CorpusCategory.DAILY_CHAT] = (scores[CorpusCategory.DAILY_CHAT] ?: 0) + 1
            }
        }

        val best = scores.maxByOrNull { it.value }
        return if (best != null && best.value > 0) best.key else CorpusCategory.OTHER
    }

    private fun keywordScore(text: String, keywords: List<String>): Int =
        keywords.count { text.contains(it) } * 2

    private fun classifyDifficulty(cjkCharCount: Int): CorpusDifficulty = when {
        cjkCharCount <= 15 -> CorpusDifficulty.SHORT
        cjkCharCount <= 40 -> CorpusDifficulty.MEDIUM
        else -> CorpusDifficulty.LONG
    }

    private fun classifyStyle(text: String): CorpusStyle = when {
        QUESTION_MARKERS.any { text.contains(it) } -> CorpusStyle.QUESTION
        text.contains('！') || text.contains('!') -> CorpusStyle.EXCLAMATION
        DIALOGUE_MARKERS.any { text.contains(it) } || text.contains('“') || text.contains('「') ->
            CorpusStyle.DIALOGUE
        else -> CorpusStyle.STATEMENT
    }

    private fun estimateDurationSeconds(text: String, cjkCount: Int): Double {
        val latinWords = Regex("""[A-Za-z0-9]+""").findAll(text).count()
        val pauseBonus = text.count { it == '，' || it == '、' || it == '；' } * 0.2
        val seconds = (cjkCount / 4.2) + (latinWords * 0.45) + pauseBonus
        return roundOneDecimal(seconds.coerceAtLeast(0.8))
    }

    private fun buildTags(
        category: CorpusCategory,
        difficulty: CorpusDifficulty,
        style: CorpusStyle,
        cjkCount: Int
    ): List<String> = buildList {
        add("zh-CN")
        add(category.code)
        add(difficulty.code)
        add(style.code)
        if (cjkCount in 8..35) {
            add("vocal_ready")
        }
    }

    private fun computeQualityScore(
        text: String,
        cjkCount: Int,
        cjkRatio: Double,
        hadRedaction: Boolean
    ): Int {
        var score = 50
        if (cjkCount in 8..60) score += 20 else if (cjkCount in 5..90) score += 10
        if (cjkRatio >= 0.80) score += 15 else if (cjkRatio >= 0.60) score += 8
        if (text.lastOrNull() in setOf('。', '！', '？', '!', '?')) score += 10
        if (hadRedaction) score -= 20
        return score.coerceIn(0, 100)
    }

    private fun isCjkIdeograph(ch: Char): Boolean {
        val code = ch.code
        return code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF
    }

    private fun isPunctuationChar(ch: Char): Boolean {
        val type = Character.getType(ch)
        return type == Character.CONNECTOR_PUNCTUATION.toInt() ||
            type == Character.DASH_PUNCTUATION.toInt() ||
            type == Character.START_PUNCTUATION.toInt() ||
            type == Character.END_PUNCTUATION.toInt() ||
            type == Character.INITIAL_QUOTE_PUNCTUATION.toInt() ||
            type == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
            type == Character.OTHER_PUNCTUATION.toInt()
    }

    private fun roundOneDecimal(value: Double): Double = (value * 10.0).roundToInt() / 10.0
}
