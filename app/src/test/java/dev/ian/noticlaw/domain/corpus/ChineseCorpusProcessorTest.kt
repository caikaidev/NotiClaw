package dev.ian.noticlaw.domain.corpus

import dev.ian.noticlaw.domain.notification.ObservationStatus
import dev.ian.noticlaw.testNotification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChineseCorpusProcessorTest {

    @Test
    fun extractsSplitsAndClassifiesDailyChineseUtterances() {
        val notification = testNotification(
            status = ObservationStatus.COMPLETE,
            packageName = "com.example.work",
            title = "项目群",
            body = "明天的项目需求评审会议改到下午三点举行。请问大家都能准时参加吗？"
        )

        val candidates = ChineseCorpusProcessor.extractFromNotification(notification)

        assertEquals(2, candidates.size)
        assertEquals("明天的项目需求评审会议改到下午三点举行。", candidates[0].text)
        assertTrue(candidates[0].titleZh.isNotBlank())
        assertTrue(candidates[0].titleZh.length <= 10)
        assertEquals(CorpusCategory.WORK_OFFICE, candidates[0].category)
        assertEquals(CorpusDifficulty.MEDIUM, candidates[0].difficulty)
        assertEquals(CorpusStyle.STATEMENT, candidates[0].style)
        assertTrue(candidates[0].autoApproved)

        assertEquals("请问大家都能准时参加吗？", candidates[1].text)
        assertEquals(CorpusStyle.QUESTION, candidates[1].style)
        assertEquals(CorpusDifficulty.SHORT, candidates[1].difficulty)
    }

    @Test
    fun derivesShortChineseTitleWithinTenChars() {
        assertEquals("我这边已经更新了最新", ChineseCorpusProcessor.deriveShortTitleZh("我这边已经更新了最新进度，可以看一下吗？"))
        assertEquals("下午三点开会", ChineseCorpusProcessor.deriveShortTitleZh("下午三点开会，请大家准时参加。"))
    }

    @Test
    fun skipsRedactedEmptyAndMediaOnlyNotifications() {
        val skippedStatuses = listOf(
            ObservationStatus.REDACTED,
            ObservationStatus.STRUCTURE_ONLY,
            ObservationStatus.MEDIA_ONLY,
            ObservationStatus.EMPTY
        )

        skippedStatuses.forEach { status ->
            val notification = testNotification(
                status = status,
                body = "这是一条不应该被采集的中文内容。"
            )
            val result = ChineseCorpusProcessor.extractFromNotification(notification)
            assertTrue("Status $status should yield empty corpus candidates", result.isEmpty())
        }
    }

    @Test
    fun skipsVerificationCodeAndEnglishOnlyMessages() {
        val candidates = ChineseCorpusProcessor.extractFromRawText(
            rawSegments = listOf(
                "您的登录验证码是 482910，请在五分钟内输入。",
                "Build succeeded in 14 seconds with zero warnings.",
                "今天天气很凉爽，适合出门散步和练习朗读。"
            )
        )

        assertEquals(1, candidates.size)
        assertEquals("今天天气很凉爽，适合出门散步和练习朗读。", candidates.first().text)
    }

    @Test
    fun redactsSensitiveTokensAndStripsEmojiLocally() {
        val candidates = ChineseCorpusProcessor.extractFromRawText(
            rawSegments = listOf(
                "小王: 明天下午一起去喝咖啡吧😊 详情见 https://example.test/abc 联系电话 13800138000"
            )
        )

        assertEquals(1, candidates.size)
        val candidate = candidates.first()
        assertFalse(candidate.text.contains("https://"))
        assertFalse(candidate.text.contains("13800138000"))
        assertFalse(candidate.text.contains("😊"))
        assertTrue(candidate.text.contains("明天下午一起去喝咖啡吧"))
        // Redacted utterances remain pending for manual verification instead of auto-approving.
        assertFalse(candidate.autoApproved)
    }

    @Test
    fun deduplicatesIdenticalUtterancesAcrossPunctuationVariants() {
        val candidates = ChineseCorpusProcessor.extractFromRawText(
            rawSegments = listOf(
                "今天晚饭我们一起去吃火锅吧！",
                "今天晚饭我们一起去吃火锅吧"
            )
        )

        assertEquals(1, candidates.size)
    }

    @Test
    fun summarizesApprovedPendingExcludedAndVocalLabReadiness() {
        val items = listOf(
            sampleItem(
                id = 1,
                status = CorpusStatus.APPROVED,
                category = CorpusCategory.DAILY_CHAT,
                chars = 12,
                duration = 2.9,
                englishText = "Let's grab coffee tomorrow afternoon."
            ),
            sampleItem(
                id = 2,
                status = CorpusStatus.PENDING,
                category = CorpusCategory.WORK_OFFICE,
                chars = 20,
                duration = 4.8,
                englishText = null
            ),
            sampleItem(
                id = 3,
                status = CorpusStatus.APPROVED,
                category = CorpusCategory.DAILY_CHAT,
                chars = 10,
                duration = 2.4,
                englishText = "  Let's grab coffee tomorrow afternoon.  "
            ),
            sampleItem(
                id = 4,
                status = CorpusStatus.EXCLUDED,
                category = CorpusCategory.OTHER,
                chars = 15,
                duration = 3.5,
                englishText = "Should be excluded."
            )
        )

        val summary = ChineseCorpusProcessor.summarize(items)

        assertEquals(4, summary.totalItems)
        assertEquals(2, summary.approvedItems)
        assertEquals(1, summary.pendingItems)
        assertEquals(1, summary.excludedItems)
        assertEquals(1, summary.vocalLabReadyItems)
        assertEquals(1, summary.needsEnglishItems)
        assertEquals(42, summary.totalCjkChars)
        assertEquals(10.1, summary.totalEstimatedDurationSec, 0.01)
        assertEquals(2, summary.categoryCounts[CorpusCategory.DAILY_CHAT])
        assertEquals(1, summary.categoryCounts[CorpusCategory.WORK_OFFICE])
        assertEquals(null, summary.categoryCounts[CorpusCategory.OTHER])
    }

    private fun sampleItem(
        id: Long,
        status: CorpusStatus,
        category: CorpusCategory,
        chars: Int,
        duration: Double,
        englishText: String? = null
    ): CorpusItem = CorpusItem(
        id = id,
        text = "测试中文语料示例内容",
        titleZh = "测试示例",
        englishText = englishText,
        vocalLabLevel = VocalLabLevel.IMPORTED,
        ipaUs = null,
        ipaUk = null,
        focusHintZh = null,
        chunks = emptyList(),
        fingerprint = "fp_$id",
        category = category,
        difficulty = CorpusDifficulty.MEDIUM,
        style = CorpusStyle.STATEMENT,
        status = status,
        cjkCharCount = chars,
        estimatedDurationSec = duration,
        tags = listOf("zh-CN", category.code),
        qualityScore = 85,
        sourcePackage = "com.example.app",
        sourceAppName = "Example",
        occurrenceCount = 1,
        createdAt = 1_700_000_000_000L,
        lastSeenAt = 1_700_000_000_000L
    )
}
