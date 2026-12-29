package dev.ian.noticlaw.domain.ear

import dev.ian.noticlaw.domain.notification.ContentCompleteness
import dev.ian.noticlaw.domain.notification.ObservationStatus
import dev.ian.noticlaw.testNotification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EarTruncationDetectorTest {

    @Test
    fun detectsEllipsisEndingsAndCleansFragment() {
        val asciiDots = EarTruncationDetector.detectText("Your flight CA1831 has been delayed due to...")
        assertTrue(asciiDots.isTruncated)
        assertTrue(TruncationReason.TRAILING_ELLIPSIS in asciiDots.reasons)
        assertEquals("Your flight CA1831 has been delayed due to", asciiDots.cleanedFragment)

        val unicodeEllipsis = EarTruncationDetector.detectText("您的快递已到达小区西门快递柜，请于今日…")
        assertTrue(unicodeEllipsis.isTruncated)
        assertTrue(TruncationReason.TRAILING_ELLIPSIS in unicodeEllipsis.reasons)
        assertEquals("您的快递已到达小区西门快递柜，请于今日", unicodeEllipsis.cleanedFragment)

        val doubleDots = EarTruncationDetector.detectText("Meeting moved to Room 302..")
        assertTrue(doubleDots.isTruncated)
        assertTrue(TruncationReason.TRAILING_ELLIPSIS in doubleDots.reasons)
    }

    @Test
    fun detectsTrailingViewMorePromptsInChineseAndEnglish() {
        val zhMore = EarTruncationDetector.detectText("【系统通知】今晚凌晨进行维护，期间部分服务将暂停 查看更多")
        assertTrue(zhMore.isTruncated)
        assertTrue(TruncationReason.TRAILING_MORE_PROMPT in zhMore.reasons)
        assertFalse(zhMore.cleanedFragment.contains("查看更多"))

        val zhExpand = EarTruncationDetector.detectText("关于下周项目排期的调整方案...展开全文")
        assertTrue(zhExpand.isTruncated)
        assertTrue(TruncationReason.TRAILING_MORE_PROMPT in zhExpand.reasons)
        assertTrue(zhExpand.cleanedFragment.endsWith("调整方案"))

        val enMore = EarTruncationDetector.detectText("Production alert on cluster east-1... View more")
        assertTrue(enMore.isTruncated)
        assertTrue(TruncationReason.TRAILING_MORE_PROMPT in enMore.reasons)
        assertEquals("Production alert on cluster east-1", enMore.cleanedFragment)
    }

    @Test
    fun detectsLengthThresholdOnlyWhenMissingTerminalPunctuation() {
        val longChineseCut = "您的快递已经由北京朝阳分拨中心发出，目前正在发往海淀区中关村软件园二期西门驿站，预计今天下午五点前送达请您注意查收"
        assertTrue(longChineseCut.length >= EarTruncationDetector.CJK_LENGTH_THRESHOLD)
        val zhAnalysis = EarTruncationDetector.detectText(longChineseCut)
        assertTrue(zhAnalysis.isTruncated)
        assertTrue(TruncationReason.LENGTH_THRESHOLD in zhAnalysis.reasons)

        val longChineseComplete = "$longChineseCut。"
        val zhCompleteAnalysis = EarTruncationDetector.detectText(longChineseComplete)
        assertFalse(
            "Complete sentence ending with period should not trigger length threshold: ${zhCompleteAnalysis.reasons}",
            zhCompleteAnalysis.isTruncated
        )

        val longEnglishCut = "Your deployment pipeline for service payments-api version three on the staging cluster has completed integration checks and is awaiting approval for release"
        assertTrue(longEnglishCut.length >= EarTruncationDetector.LATIN_LENGTH_THRESHOLD)
        val enAnalysis = EarTruncationDetector.detectText(longEnglishCut)
        assertTrue(enAnalysis.isTruncated)
        assertTrue(TruncationReason.LENGTH_THRESHOLD in enAnalysis.reasons)

        val longEnglishComplete = "$longEnglishCut."
        assertFalse(EarTruncationDetector.detectText(longEnglishComplete).isTruncated)
    }

    @Test
    fun detectsUnclosedPunctuationWithoutFalsePositivesOnApostrophes() {
        val unclosedChineseParen = EarTruncationDetector.detectText("外卖骑手已接单（预计二十分钟")
        assertTrue(unclosedChineseParen.isTruncated)
        assertTrue(TruncationReason.UNCLOSED_PUNCTUATION in unclosedChineseParen.reasons)

        val unclosedAsciiBracket = EarTruncationDetector.detectText("New comment on [PR 42")
        assertTrue(unclosedAsciiBracket.isTruncated)
        assertTrue(TruncationReason.UNCLOSED_PUNCTUATION in unclosedAsciiBracket.reasons)

        val unclosedQuote = EarTruncationDetector.detectText("Alex replied: \"Can we move the review")
        assertTrue(unclosedQuote.isTruncated)
        assertTrue(TruncationReason.UNCLOSED_PUNCTUATION in unclosedQuote.reasons)

        val unclosedBookTitle = EarTruncationDetector.detectText("请查收《第三季度项目复盘")
        assertTrue(unclosedBookTitle.isTruncated)
        assertTrue(TruncationReason.UNCLOSED_PUNCTUATION in unclosedBookTitle.reasons)

        // Balanced delimiters and English contractions must NOT be flagged.
        assertFalse(EarTruncationDetector.detectText("I'm on my way, don't worry about Alex's bag.").isTruncated)
        assertFalse(EarTruncationDetector.detectText("(Update) Meeting moved to 3 PM.").isTruncated)
        assertFalse(EarTruncationDetector.detectText("【快递通知】包裹已送达。").isTruncated)
    }

    @Test
    fun detectsDanglingPunctuationAndConnectorsWithoutFlaggingShortNormalChat() {
        val trailingComma = EarTruncationDetector.detectText("Please bring your laptop, badge,")
        assertTrue(trailingComma.isTruncated)
        assertTrue(TruncationReason.DANGLING_CONNECTOR_OR_WORD in trailingComma.reasons)

        val trailingChineseColon = EarTruncationDetector.detectText("明天上午会议议题如下：")
        assertTrue(trailingChineseColon.isTruncated)
        assertTrue(TruncationReason.DANGLING_CONNECTOR_OR_WORD in trailingChineseColon.reasons)

        val danglingEnglishWord = EarTruncationDetector.detectText("Your parcel is out for delivery with")
        assertTrue(danglingEnglishWord.isTruncated)
        assertTrue(TruncationReason.DANGLING_CONNECTOR_OR_WORD in danglingEnglishWord.reasons)

        val danglingChineseParticle = EarTruncationDetector.detectText("您的快递已经到达小区门口的")
        assertTrue(danglingChineseParticle.isTruncated)
        assertTrue(TruncationReason.DANGLING_CONNECTOR_OR_WORD in danglingChineseParticle.reasons)

        // Normal short conversational messages without punctuation must NOT be flagged.
        assertFalse(EarTruncationDetector.detectText("晚上回家吃饭吗").isTruncated)
        assertFalse(EarTruncationDetector.detectText("明天上午十点开会").isTruncated)
        assertFalse(EarTruncationDetector.detectText("See you at seven").isTruncated)
        assertFalse(EarTruncationDetector.detectText("Dinner is ready").isTruncated)
    }

    @Test
    fun respectsObservationFlagButAvoidsFalsePositiveWhenBigTextIsComplete() {
        val truncatedNotification = testNotification(
            status = ObservationStatus.POSSIBLY_TRUNCATED,
            title = "Courier",
            body = "Your parcel is ready at locker..."
        ).copy(
            observation = testNotification(status = ObservationStatus.POSSIBLY_TRUNCATED).observation.copy(
                possiblyTruncated = true,
                completeness = ContentCompleteness.POSSIBLY_TRUNCATED
            )
        )
        val flagged = EarTruncationDetector.detect(
            notification = truncatedNotification,
            primaryBody = "Your parcel is ready at locker",
            usedBigText = false
        )
        assertTrue(flagged.isTruncated)
        assertTrue(TruncationReason.OBSERVATION_FLAG in flagged.reasons)

        // When bigText is complete and substantially longer than truncated preview body,
        // do not falsely mark bigText as truncated.
        val expandedComplete = truncatedNotification.copy(
            body = "Hi team, the release...",
            bigText = "Hi team, the release is scheduled for 5 PM today after QA sign-off."
        )
        val bigTextResult = EarTruncationDetector.detect(
            notification = expandedComplete,
            primaryBody = expandedComplete.bigText!!,
            usedBigText = true
        )
        assertFalse(bigTextResult.isTruncated)
    }

    @Test
    fun failsOpenOnNullOrBlankInputs() {
        assertFalse(EarTruncationDetector.detectText(null).isTruncated)
        assertFalse(EarTruncationDetector.detectText("").isTruncated)
        assertFalse(EarTruncationDetector.detectText("   \n\t ").isTruncated)
    }
}
