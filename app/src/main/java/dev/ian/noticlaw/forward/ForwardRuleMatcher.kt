package dev.ian.noticlaw.forward

import dev.ian.noticlaw.domain.analyzer.Priority

/** Why a message was not forwarded; the value is what support logs show. */
enum class ForwardRejection(val code: String) {
    FORWARDING_OFF("forwarding_off"),
    SMS_SOURCE_OFF("sms_source_off"),
    EMPTY_BODY("empty_body"),
    NO_TARGETS("no_targets"),
    PACKAGE_NOT_SELECTED("package_not_selected"),
    PRIORITY_TOO_LOW("priority_too_low"),
    SENDER_MISMATCH("sender_mismatch"),
    CONTENT_MISMATCH("content_mismatch"),
    PRESENCE("presence"),
    TARGETS_NOT_CONFIGURED("targets_not_configured"),
    DUPLICATE("duplicate")
}

class ForwardRuleMatcher(private val deviceState: DeviceStateChecker) {

    fun matches(rule: ForwardRule, message: ForwardMessage, priority: Priority): Boolean =
        evaluate(rule, message, priority) == null

    /**
     * Charge notices bypass the content, AI-priority and presence conditions so a
     * debit is pushed at once, but stay limited to the user's chosen source apps.
     */
    fun matchesCharge(rule: ForwardRule, message: ForwardMessage): Boolean =
        message.charge != null && evaluateCharge(rule, message) == null

    /**
     * Returns the first condition that rejects the message, or null when it matches.
     * [packageFilterApplies] is false for sources forwarded on their own switch (SMS).
     */
    fun evaluate(
        rule: ForwardRule,
        message: ForwardMessage,
        priority: Priority,
        packageFilterApplies: Boolean = true
    ): ForwardRejection? {
        if (rule.targets.isEmpty()) return ForwardRejection.NO_TARGETS
        if (packageFilterApplies && !matchesPackage(rule, message)) return ForwardRejection.PACKAGE_NOT_SELECTED
        if (!rule.matchesPriority(priority)) return ForwardRejection.PRIORITY_TOO_LOW
        if (!matchesPattern(rule.senderPattern, message.sender, message.title)) return ForwardRejection.SENDER_MISMATCH
        if (!matchesContent(rule, message.body)) return ForwardRejection.CONTENT_MISMATCH
        // Checked last: it is the only condition that touches system services.
        if (rule.onlyWhenLockedOrScreenOff && !deviceState.isAway(rule.minAwayMillis)) return ForwardRejection.PRESENCE
        return null
    }

    fun evaluateCharge(
        rule: ForwardRule,
        message: ForwardMessage,
        packageFilterApplies: Boolean = true
    ): ForwardRejection? {
        if (rule.targets.isEmpty()) return ForwardRejection.NO_TARGETS
        if (packageFilterApplies && !matchesPackage(rule, message)) return ForwardRejection.PACKAGE_NOT_SELECTED
        return null
    }

    private fun matchesPackage(rule: ForwardRule, message: ForwardMessage): Boolean =
        rule.packages.isEmpty() || message.packageName in rule.packages

    private fun matchesContent(rule: ForwardRule, body: String): Boolean {
        if (rule.presets.isEmpty()) return matchesPattern(rule.keywordPattern, body)
        if (rule.presets.any { it.pattern.containsMatchIn(body) }) return true
        return rule.keywordPattern.isNotBlank() && matchesPattern(rule.keywordPattern, body)
    }

    private fun matchesPattern(pattern: String, vararg candidates: String?): Boolean {
        if (pattern.isBlank()) return true
        // An invalid pattern must never widen what gets forwarded.
        val regex = compilePattern(pattern) ?: return false
        return candidates.any { it != null && regex.containsMatchIn(it) }
    }
}
