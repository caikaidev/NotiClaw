package dev.ian.noticlaw.domain.message

/** Text patterns shared by forwarding presets, charge detection and corpus labeling. */
object MessagePatterns {
    val VERIFICATION_CODE = Regex(
        "验证码|校验码|动态码|动态密码|确认码|安全码|verification code|security code|" +
            "one-time|\\botp\\b|passcode|login code",
        RegexOption.IGNORE_CASE
    )

    val URGENT_NOTICE = Regex(
        "过期|到期|失效|欠费|停机|冻结|逾期|异常登录|异地登录|账户安全|被盗|扣款失败|风险|" +
            "expire|expiring|expired|overdue|suspended|frozen|unusual (sign-in|login)|" +
            "security alert|payment (failed|due)",
        RegexOption.IGNORE_CASE
    )

    /** A 4-8 digit (or short alphanumeric) code near a verification keyword. */
    val CODE_VALUE = Regex("(?<![0-9A-Za-z])[0-9]{4,8}(?![0-9A-Za-z])")

    val CHINA_MOBILE = Regex("(?<!\\d)(?:\\+?86[-\\s]?)?1[3-9]\\d{9}(?!\\d)")

    /** Amounts written with a currency marker or the 元 suffix. */
    val AMOUNT = Regex(
        "(?:(¥|￥|RMB|CNY|人民币)\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?))|" +
            "(?:([0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s*元)",
        RegexOption.IGNORE_CASE
    )

    val LOGISTICS = Regex("快递|包裹|取件|驿站|派送|签收|运单|物流|丰巢|菜鸟")

    val PROMOTION = Regex(
        "回T退订|退订回T|拒收请回复|回复TD|优惠券|领券|限时|立减|折扣|秒杀|大促|福利|抽奖|会员日",
        RegexOption.IGNORE_CASE
    )

    fun isVerificationCode(text: String): Boolean =
        VERIFICATION_CODE.containsMatchIn(text) && CODE_VALUE.containsMatchIn(text)
}
