package dev.ian.noticlaw.forward

import dev.ian.noticlaw.domain.analyzer.Priority

class ForwardRuleMatcher(private val deviceState: DeviceStateChecker) {

    fun matches(rule: ForwardRule, message: ForwardMessage, priority: Priority): Boolean {
        if (rule.targets.isEmpty()) return false
        if (rule.packages.isNotEmpty() && message.packageName !in rule.packages) return false
        if (!rule.matchesPriority(priority)) return false
        if (!matchesPattern(rule.senderPattern, message.sender, message.title)) return false
        if (!matchesContent(rule, message.body)) return false
        // Checked last: it is the only condition that touches system services.
        if (rule.onlyWhenLockedOrScreenOff && !deviceState.isAway(rule.minAwayMillis)) return false
        return true
    }

    /**
     * Charge notices bypass the content, AI-priority and presence conditions so a
     * debit is pushed at once, but stay limited to the user's chosen source apps.
     */
    fun matchesCharge(rule: ForwardRule, message: ForwardMessage): Boolean {
        if (message.charge == null) return false
        if (rule.targets.isEmpty()) return false
        if (rule.packages.isNotEmpty() && message.packageName !in rule.packages) return false
        return true
    }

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
