package dev.ian.noticlaw.domain.message

import java.util.Locale

enum class ChargeKind {
    /** Money has already left the account. */
    DEDUCTION,

    /** A subscription or membership renewed itself. */
    AUTO_RENEWAL,

    /** A withholding agreement or password-free payment took money. */
    AUTO_DEBIT,

    /** A renewal or debit is announced for later. */
    UPCOMING,

    /** A debit was attempted and failed (insufficient balance, card issue). */
    FAILED,

    /** A running order keeps billing until the user ends it (an unreturned shared bike). */
    ONGOING
}

data class ChargeAlert(
    val kind: ChargeKind,
    /** Normalized amount such as `12.50`, or null when the text has none. */
    val amount: String?,
    val merchant: String?,
    val matchedKeyword: String
) {
    /** Short, scannable line such as `扣费 ¥6.00 · 美团单车`. */
    fun headline(): String {
        val label = when (kind) {
            ChargeKind.DEDUCTION -> "扣费"
            ChargeKind.AUTO_RENEWAL -> "自动续费"
            ChargeKind.AUTO_DEBIT -> "自动扣款"
            ChargeKind.UPCOMING -> "即将扣费"
            ChargeKind.FAILED -> "扣款失败"
            ChargeKind.ONGOING -> "持续计费"
        }
        return buildString {
            append(label)
            amount?.let { append(" ¥").append(it) }
            merchant?.let { append(" · ").append(it) }
        }
    }
}

/**
 * User-editable keyword rules for charge detection. Keywords are plain substrings,
 * not regular expressions, so a typo can never widen or break matching.
 */
data class ChargeRules(
    val enabled: Boolean = true,
    /** Forward matching messages immediately, bypassing content and presence conditions. */
    val forwardHighPriority: Boolean = true,
    /** Post a heads-up notification on this phone, even when forwarding is off. */
    val localAlert: Boolean = true,
    val keywords: List<String> = DEFAULT_KEYWORDS,
    val excludeKeywords: List<String> = DEFAULT_EXCLUDE_KEYWORDS,
    val merchants: List<String> = DEFAULT_MERCHANTS
) {
    companion object {
        /** Match even without an amount: these phrases only appear in billing notices. */
        val STRONG_KEYWORDS = listOf(
            "自动续费", "自动扣款", "自动扣费", "代扣", "免密支付", "免密扣款",
            "连续包月", "连续包季", "连续包年", "扣款失败", "扣费失败"
        )

        val DEFAULT_KEYWORDS = STRONG_KEYWORDS + listOf(
            "扣款", "扣费", "已扣除", "扣除", "续费", "支付成功", "消费", "支出",
            "交易", "付款", "已支付", "骑行卡", "月卡", "会员费"
        )

        val DEFAULT_EXCLUDE_KEYWORDS = listOf(
            "退款", "已退回", "退还", "到账", "入账", "收入", "存入", "转入", "红包",
            "验证码", "优惠券", "消费券", "领券", "满减", "回T退订", "退订回T", "拒收请回复", "首月", "立减"
        )

        val DEFAULT_MERCHANTS = listOf(
            "美团单车", "美团", "哈啰单车", "哈啰出行", "哈啰", "青桔单车", "青桔", "滴滴",
            "支付宝", "微信支付", "财付通", "京东", "淘宝", "天猫", "拼多多", "抖音",
            "饿了么", "携程", "高德", "爱奇艺", "腾讯视频", "优酷", "芒果TV", "哔哩哔哩",
            "网易云音乐", "QQ音乐", "百度网盘", "Apple", "iCloud", "App Store",
            "中国移动", "中国联通", "中国电信"
        )

        /** Splits user input on commas, Chinese commas, semicolons and line breaks. */
        fun parseList(raw: String): List<String> = raw
            .split(',', '，', ';', '；', '、', '\n')
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()

        fun formatList(values: List<String>): String = values.joinToString("，")
    }
}

/**
 * Recognizes charge, renewal and auto-debit messages (Meituan / Hello / Qingju bikes,
 * bank debits, subscriptions) and pulls out the amount and merchant.
 *
 * Fails open: anything it cannot read confidently yields null, and the message is
 * still handled by the regular forwarding rules.
 */
object ChargeSmsDetector {
    private val UPCOMING_MARKERS = Regex("将于|即将|将在|届时|明日|明天|到期后")
    private val FAILED_MARKERS = Regex("扣款失败|扣费失败|支付失败|余额不足")
    private val RENEWAL_MARKERS = Regex("续费|包月|包季|包年|订阅|会员|月卡|骑行卡")
    private val AUTO_DEBIT_MARKERS = Regex("自动扣款|自动扣费|代扣|免密")

    /**
     * Built in rather than part of the editable keyword list: saved settings keep the list
     * from when they were saved, and a running order needs no amount to be worth an alert.
     */
    private val ONGOING_MARKERS = Regex("持续计费|正在计费|订单计费|计费中|未还车")

    /**
     * Carrier-mandated opt-out footers. They appear on transactional SMS too, so they only
     * mark an advert when nothing stronger says otherwise.
     */
    private val OPT_OUT_FOOTERS = setOf("拒收请回复", "回T退订", "退订回T")

    /** Amount qualifiers that describe something other than the money taken. */
    private val NON_CHARGE_AMOUNT_PREFIX = Regex("(余额|可用|额度|累计|原价|立减|优惠|减免|返现|积分|满)[^0-9，,。；;]{0,6}$")

    private val MERCHANT_FIELD = Regex("商户(?:名称)?\\s*[:：]\\s*([^\\s,，。；;]{2,30})")
    private val MERCHANT_AT = Regex("在([^\\s,，。；;0-9][^\\s,，。；;]{1,19}?)(?:消费|支付|扣款|扣费|交易|付款)")
    private val SIGNATURE = Regex("【([^】]{2,20})】")

    fun detect(text: String, sender: String? = null, rules: ChargeRules = ChargeRules()): ChargeAlert? {
        if (!rules.enabled) return null
        val body = text.trim()
        if (body.isEmpty()) return null
        val ongoing = ONGOING_MARKERS.find(body)?.value
        val excluded = rules.excludeKeywords.filter { it.isNotBlank() && body.contains(it, ignoreCase = true) }
        if (excluded.isNotEmpty() && !(ongoing != null && excluded.all { it in OPT_OUT_FOOTERS })) {
            return null
        }
        if (ongoing != null) {
            return ChargeAlert(
                kind = ChargeKind.ONGOING,
                amount = extractAmount(body),
                merchant = SIGNATURE.find(body)?.groupValues?.get(1)
                    ?: extractMerchant(body, sender, rules.merchants),
                matchedKeyword = ongoing
            )
        }
        val keyword = rules.keywords
            .filter(String::isNotBlank)
            .sortedByDescending(String::length)
            .firstOrNull { body.contains(it, ignoreCase = true) }
            ?: return null
        val amount = extractAmount(body)
        val strong = ChargeRules.STRONG_KEYWORDS.any { body.contains(it) } ||
            AUTO_DEBIT_MARKERS.containsMatchIn(body)
        if (amount == null && !strong) return null

        return ChargeAlert(
            kind = classify(body),
            amount = amount,
            merchant = extractMerchant(body, sender, rules.merchants),
            matchedKeyword = keyword
        )
    }

    internal fun classify(body: String): ChargeKind = when {
        FAILED_MARKERS.containsMatchIn(body) -> ChargeKind.FAILED
        UPCOMING_MARKERS.containsMatchIn(body) -> ChargeKind.UPCOMING
        AUTO_DEBIT_MARKERS.containsMatchIn(body) -> ChargeKind.AUTO_DEBIT
        RENEWAL_MARKERS.containsMatchIn(body) -> ChargeKind.AUTO_RENEWAL
        else -> ChargeKind.DEDUCTION
    }

    internal fun extractAmount(body: String): String? {
        for (match in MessagePatterns.AMOUNT.findAll(body)) {
            val before = body.substring(0, match.range.first)
            if (NON_CHARGE_AMOUNT_PREFIX.containsMatchIn(before.takeLast(12))) continue
            val raw = match.groups[2]?.value ?: match.groups[3]?.value ?: continue
            val normalized = raw.replace(",", "")
            val value = normalized.toBigDecimalOrNull() ?: continue
            if (value.signum() <= 0) continue
            return String.format(Locale.ROOT, "%.2f", value)
        }
        return null
    }

    internal fun extractMerchant(body: String, sender: String?, merchants: List<String>): String? {
        // The earliest mention wins ("【青桔】…从微信支付扣除" is a Qingju charge), widened to a
        // more specific name that contains it ("【美团】…美团单车…" is a Meituan bike charge).
        val found = merchants.filter(String::isNotBlank)
            .mapNotNull { name ->
                body.indexOf(name, ignoreCase = true).takeIf { it >= 0 }?.let { index -> name to index }
            }
        found.minWithOrNull(compareBy<Pair<String, Int>> { it.second }.thenByDescending { it.first.length })
            ?.let { (earliest, _) ->
                return found.map { it.first }
                    .filter { it.length > earliest.length && it.startsWith(earliest, ignoreCase = true) }
                    .maxByOrNull(String::length)
                    ?: earliest
            }
        MERCHANT_FIELD.find(body)?.groupValues?.get(1)?.let { return it }
        MERCHANT_AT.find(body)?.groupValues?.get(1)?.let { return it }
        SIGNATURE.find(body)?.groupValues?.get(1)?.let { return it }
        return sender?.trim()
            ?.takeIf { it.isNotEmpty() && it.none(Char::isDigit) && it.length <= 20 }
    }
}
