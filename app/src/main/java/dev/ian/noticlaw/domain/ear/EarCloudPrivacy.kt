package dev.ian.noticlaw.domain.ear

import dev.ian.noticlaw.domain.message.MessagePatterns
import dev.ian.noticlaw.domain.message.MessageRedactor
import dev.ian.noticlaw.domain.message.RedactionOptions

/**
 * Sensitivity classification for optional cloud relay rewriting.
 * Verification codes, financial/banking notices, and private personal chats
 * stay on-device by default and never cross the network.
 */
enum class EarSensitivityCategory {
    SAFE_FOR_CLOUD,
    VERIFICATION_CODE,
    FINANCIAL,
    PRIVATE_CHAT
}

sealed interface EarCloudEgressDecision {
    data object Allowed : EarCloudEgressDecision
    data class Blocked(val category: EarSensitivityCategory) : EarCloudEgressDecision
}

/**
 * Determines whether a notification candidate is eligible for redacted cloud rewriting.
 * Sensitive classes (verification codes, financial notices, and private chats by default)
 * are always routed locally (local model or deterministic English template).
 */
object EarCloudSensitivityPolicy {

    private val FINANCIAL_PACKAGE_HINTS = listOf(
        "alipay",
        "bank",
        "icbc",
        "ccb",
        "cmb",
        "boc",
        "abchina",
        "psbc",
        "citic",
        "pingan",
        "spdb",
        "cib",
        "hxb",
        "cebbank",
        "unionpay",
        "wallet",
        "finance",
        "stock",
        "broker",
        "futu",
        "tiger",
        "xueqiu",
        "eastmoney",
        "tonghuashun"
    )

    private val FINANCIAL_KEYWORDS = listOf(
        "银行", "转账", "收款", "付款", "扣款", "扣费", "消费", "支出", "入账", "到账",
        "信用卡", "借记卡", "储蓄卡", "账单", "余额", "理财", "基金", "股票", "证券",
        "贷款", "还款", "花呗", "借呗", "白条", "微信支付", "支付宝", "财付通", "银联",
        "自动续费", "免密支付", "社保", "公积金", "个税", "税务", "尾号",
        "bank", "payment", "charged", "debit", "credit card", "balance", "invoice", "wire transfer"
    )

    private val PRIVATE_CHAT_PACKAGES = setOf(
        "com.tencent.mm",
        "com.tencent.mobileqq",
        "com.tencent.tim",
        "com.whatsapp",
        "org.telegram.messenger",
        "org.thunderdog.challegram",
        "org.thoughtcrime.securesms",
        "com.android.mms",
        "com.vivo.message",
        "com.google.android.apps.messaging",
        "com.samsung.android.messaging",
        "com.android.messaging"
    )

    private val NON_PRIVATE_SERVICE_HINTS = listOf(
        "快递", "包裹", "菜鸟", "丰巢", "顺丰", "中通", "圆通", "申通", "韵达", "京东物流",
        "外卖", "骑手", "航班", "高铁", "火车", "机票", "打车", "天气", "暴雨", "台风",
        "日程", "提醒", "预约", "系统更新", "会议", "评审", "审批"
    )

    fun evaluate(
        candidate: EarBriefingCandidate,
        allowPrivateChatsToCloud: Boolean = false
    ): EarCloudEgressDecision {
        val combined = listOfNotNull(
            candidate.sanitizedTitle,
            candidate.sanitizedText,
            candidate.sanitizedContext
        ).joinToString(" ")

        if (MessagePatterns.isVerificationCode(combined)) {
            return EarCloudEgressDecision.Blocked(EarSensitivityCategory.VERIFICATION_CODE)
        }

        if (isFinancial(candidate, combined)) {
            return EarCloudEgressDecision.Blocked(EarSensitivityCategory.FINANCIAL)
        }

        if (!allowPrivateChatsToCloud && isPrivateChat(candidate, combined)) {
            return EarCloudEgressDecision.Blocked(EarSensitivityCategory.PRIVATE_CHAT)
        }

        return EarCloudEgressDecision.Allowed
    }

    internal fun isFinancial(candidate: EarBriefingCandidate, combinedText: String): Boolean {
        if (candidate.chargeAlert != null) return true
        val pkgLower = candidate.packageName.lowercase()
        if (FINANCIAL_PACKAGE_HINTS.any { pkgLower.contains(it) }) return true
        val lower = combinedText.lowercase()
        return FINANCIAL_KEYWORDS.any { keyword -> lower.contains(keyword) }
    }

    internal fun isPrivateChat(candidate: EarBriefingCandidate, combinedText: String): Boolean {
        if (candidate.packageName !in PRIVATE_CHAT_PACKAGES) return false
        // SMS/chat service notifications (e.g., carrier parcel or flight alerts) may still be
        // non-private ONLY when the package is SMS and clearly a service update; personal chat
        // apps (WeChat/QQ/WhatsApp/Telegram) are always treated as private chats by default.
        val isSms = candidate.packageName.contains("mms", ignoreCase = true) ||
            candidate.packageName.contains("messaging", ignoreCase = true) ||
            candidate.packageName == "com.vivo.message"
        if (isSms && NON_PRIVATE_SERVICE_HINTS.any { combinedText.contains(it) }) {
            return false
        }
        return true
    }
}

/**
 * Result of local rule-based redaction prior to any optional cloud rewrite call.
 */
data class CloudRedactionResult(
    val redactedText: String,
    val redactedFields: Set<String>
)

/**
 * Local rule-based redactor applied BEFORE sending text to the Cloudflare Workers AI relay.
 * Masks phone numbers, monetary amounts, verification codes, personal names, street/unit
 * addresses, IDs, emails, URLs, and long numeric identifiers so raw notification PII
 * never leaves the phone.
 */
object EarCloudRedactor {

    private val URL_PATTERN = Regex("""https?://\S+|www\.\S+""", RegexOption.IGNORE_CASE)
    private val EMAIL_PATTERN = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
    private val CHINA_ID_PATTERN = Regex("""(?<!\d)\d{17}[\dXx](?!\d)""")
    private val LANDLINE_PATTERN = Regex("""(?<!\d)0\d{2,3}[-\s]?\d{7,8}(?!\d)""")
    private val MASKED_PHONE_PATTERN = Regex("""(?:\+?86[-\s]?)?1[3-9]\d\*{4}\d{4}""")
    private val LONG_DIGITS_PATTERN = Regex("""(?<!\d)\d{8,20}(?!\d)""")
    private val CURRENCY_AMOUNT_PATTERN = Regex(
        """(?:¥|￥|RMB|CNY|USD|\$)\s*\d+(?:,\d{3})*(?:\.\d{1,2})?|\d+(?:,\d{3})*(?:\.\d{1,2})?\s*(?:元|块钱|块|美元|人民币)""",
        RegexOption.IGNORE_CASE
    )
    private val MASKED_AMOUNT_PATTERN = Regex("""(?:¥|￥|RMB|CNY|\$)?\*{2,}\.\*{2}元?""")
    private val LABELED_PERSON_PATTERN = Regex(
        """(收件人|寄件人|联系人|下单人|乘车人|客户|姓名|师傅)\s*[:：]?\s*([\u4E00-\u9FFF]{2,4}|[A-Za-z][A-Za-z .'-]{1,20})"""
    )
    private val HONORIFIC_ZH_NAME_PATTERN = Regex(
        """([\u4E00-\u9FFF]{1,3})(先生|女士|小姐|老师|经理|医生|师傅|总)"""
    )
    private val HONORIFIC_EN_NAME_PATTERN = Regex(
        """\b(Mr\.?|Ms\.?|Mrs\.?|Dr\.?)\s+[A-Z][a-z]+(?:\s+[A-Z][a-z]+)?\b"""
    )
    private val ZH_ADDRESS_PATTERN = Regex(
        """(?:[\u4E00-\u9FFF]{2,8}(?:省|市|区|县|镇|乡))?[\u4E00-\u9FFF0-9A-Za-z]{2,14}(?:街道|大道|路|街|巷|弄|小区|花园|公寓|大厦|广场|中心|园区|村|里)(?:[0-9A-Za-z一二三四五六七八九十东越南西北门号楼栋单元室层座\-#]{1,18})?"""
    )
    private val UNIT_ROOM_PATTERN = Regex(
        """\b\d{1,4}\s*(?:号楼|栋|幢|单元|层|楼|室|号)\s*(?:\d{1,4}\s*(?:单元|层|室|号))?"""
    )
    private val EN_ADDRESS_PATTERN = Regex(
        """\b\d{1,5}\s+[A-Z][A-Za-z0-9.\s]{2,28}\b(?:Street|St\.?|Avenue|Ave\.?|Road|Rd\.?|Boulevard|Blvd\.?|Drive|Dr\.?|Lane|Ln\.?|Apt\.?\s*\d+)\b""",
        RegexOption.IGNORE_CASE
    )
    private val MULTI_SPACE_PATTERN = Regex("""\s+""")

    fun redactForCloud(
        rawText: String,
        senderName: String? = null
    ): CloudRedactionResult {
        val redactedFields = linkedSetOf<String>()
        var text = rawText.trim()
        if (text.isEmpty()) {
            return CloudRedactionResult("", emptySet())
        }

        // 1. Verification codes + phone numbers + amounts via MessageRedactor first.
        val afterBase = MessageRedactor.redact(
            text,
            RedactionOptions(
                maskPhoneNumbers = true,
                maskVerificationCodes = true,
                maskAmounts = true
            )
        )
        if (afterBase != text) {
            if (MessagePatterns.isVerificationCode(text)) redactedFields += "code"
            if (MessagePatterns.CHINA_MOBILE.containsMatchIn(text)) redactedFields += "phone"
            if (MessagePatterns.AMOUNT.containsMatchIn(text)) redactedFields += "amount"
            text = afterBase
        }

        // 2. Replace masked/remaining phones, landlines, and amounts with clean placeholders.
        if (MASKED_PHONE_PATTERN.containsMatchIn(text)) {
            redactedFields += "phone"
            text = MASKED_PHONE_PATTERN.replace(text, "[PHONE]")
        }
        if (LANDLINE_PATTERN.containsMatchIn(text)) {
            redactedFields += "phone"
            text = LANDLINE_PATTERN.replace(text, "[PHONE]")
        }
        if (CURRENCY_AMOUNT_PATTERN.containsMatchIn(text)) {
            redactedFields += "amount"
            text = CURRENCY_AMOUNT_PATTERN.replace(text, "[AMOUNT]")
        }
        if (MASKED_AMOUNT_PATTERN.containsMatchIn(text)) {
            redactedFields += "amount"
            text = MASKED_AMOUNT_PATTERN.replace(text, "[AMOUNT]")
        }

        // 3. URLs, emails, China IDs, and long numeric tracking/account strings.
        if (URL_PATTERN.containsMatchIn(text)) {
            redactedFields += "url"
            text = URL_PATTERN.replace(text, "[LINK]")
        }
        if (EMAIL_PATTERN.containsMatchIn(text)) {
            redactedFields += "email"
            text = EMAIL_PATTERN.replace(text, "[EMAIL]")
        }
        if (CHINA_ID_PATTERN.containsMatchIn(text)) {
            redactedFields += "id"
            text = CHINA_ID_PATTERN.replace(text, "[ID]")
        }
        if (LONG_DIGITS_PATTERN.containsMatchIn(text)) {
            redactedFields += "number"
            text = LONG_DIGITS_PATTERN.replace(text, "[NUMBER]")
        }

        // 4. Personal names (explicit sender echo, labeled contact, honorific names).
        val cleanSender = senderName?.trim()?.takeIf { it.length >= 2 }
        if (cleanSender != null && text.contains(cleanSender, ignoreCase = true)) {
            redactedFields += "name"
            text = text.replace(cleanSender, "[NAME]", ignoreCase = true)
        }
        if (LABELED_PERSON_PATTERN.containsMatchIn(text)) {
            redactedFields += "name"
            text = LABELED_PERSON_PATTERN.replace(text) { m -> "${m.groupValues[1]}：[NAME]" }
        }
        if (HONORIFIC_ZH_NAME_PATTERN.containsMatchIn(text)) {
            redactedFields += "name"
            text = HONORIFIC_ZH_NAME_PATTERN.replace(text, "[NAME]")
        }
        if (HONORIFIC_EN_NAME_PATTERN.containsMatchIn(text)) {
            redactedFields += "name"
            text = HONORIFIC_EN_NAME_PATTERN.replace(text, "[NAME]")
        }

        // 5. Addresses (Chinese street/community/building/unit and English street addresses).
        if (ZH_ADDRESS_PATTERN.containsMatchIn(text)) {
            redactedFields += "address"
            text = ZH_ADDRESS_PATTERN.replace(text, "[ADDRESS]")
        }
        if (UNIT_ROOM_PATTERN.containsMatchIn(text)) {
            redactedFields += "address"
            text = UNIT_ROOM_PATTERN.replace(text, "[ADDRESS]")
        }
        if (EN_ADDRESS_PATTERN.containsMatchIn(text)) {
            redactedFields += "address"
            text = EN_ADDRESS_PATTERN.replace(text, "[ADDRESS]")
        }

        // 6. Collapse repeated placeholders and whitespace.
        text = text.replace(Regex("""(\[(?:PHONE|AMOUNT|NAME|ADDRESS|CODE|NUMBER|ID|LINK|EMAIL)])(?:\s*\1)+"""), "$1")
        text = MULTI_SPACE_PATTERN.replace(text, " ").trim()

        return CloudRedactionResult(
            redactedText = text,
            redactedFields = redactedFields
        )
    }
}
