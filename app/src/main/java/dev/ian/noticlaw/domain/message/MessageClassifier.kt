package dev.ian.noticlaw.domain.message

/** Labels attached to collected notification / SMS samples. */
enum class MessageLabel(val code: String) {
    VERIFICATION_CODE("verification_code"),
    CHARGE("charge"),
    URGENT("urgent"),
    LOGISTICS("logistics"),
    PROMOTION("promotion"),
    OTHER("other");

    companion object {
        fun fromCode(code: String): MessageLabel? = entries.firstOrNull { it.code == code.trim() }

        fun decode(codes: String?): List<MessageLabel> =
            codes.orEmpty().split(',').mapNotNull(::fromCode)

        fun encode(labels: Collection<MessageLabel>): String =
            labels.sortedBy { it.ordinal }.joinToString(",") { it.code }
    }
}

data class MessageClassification(
    val labels: List<MessageLabel>,
    val charge: ChargeAlert?
)

object MessageClassifier {
    fun classify(
        text: String,
        sender: String? = null,
        chargeRules: ChargeRules = ChargeRules()
    ): MessageClassification {
        val charge = ChargeSmsDetector.detect(text, sender, chargeRules)
        val labels = buildList {
            if (MessagePatterns.isVerificationCode(text)) add(MessageLabel.VERIFICATION_CODE)
            if (charge != null) add(MessageLabel.CHARGE)
            if (MessagePatterns.URGENT_NOTICE.containsMatchIn(text)) add(MessageLabel.URGENT)
            if (MessagePatterns.LOGISTICS.containsMatchIn(text)) add(MessageLabel.LOGISTICS)
            if (MessagePatterns.PROMOTION.containsMatchIn(text)) add(MessageLabel.PROMOTION)
            if (isEmpty()) add(MessageLabel.OTHER)
        }
        return MessageClassification(labels, charge)
    }
}
