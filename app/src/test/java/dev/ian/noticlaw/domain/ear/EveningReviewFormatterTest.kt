package dev.ian.noticlaw.domain.ear

import dev.ian.noticlaw.domain.corpus.CorpusCategory
import dev.ian.noticlaw.domain.corpus.CorpusDifficulty
import dev.ian.noticlaw.domain.corpus.CorpusItem
import dev.ian.noticlaw.domain.corpus.CorpusStatus
import dev.ian.noticlaw.domain.corpus.CorpusStyle
import dev.ian.noticlaw.domain.corpus.VocalLabLevel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EveningReviewFormatterTest {

    @Test
    fun formatsEveningReviewJsonVocalLabAndMarkdownWithSourceDateAndKeyPhrases() {
        val items = listOf(
            CorpusItem(
                id = 7L,
                text = "您的快递已到达菜鸟驿站",
                titleZh = "快递到达驿站",
                englishText = "Your package is ready to pick up.",
                vocalLabLevel = VocalLabLevel.DAILY,
                ipaUs = null,
                ipaUk = null,
                focusHintZh = null,
                chunks = emptyList(),
                fingerprint = "fp1",
                category = CorpusCategory.LIFE_SERVICE,
                difficulty = CorpusDifficulty.SHORT,
                style = CorpusStyle.STATEMENT,
                status = CorpusStatus.APPROVED,
                cjkCharCount = 11,
                estimatedDurationSec = 2.5,
                tags = listOf("ear_learning", "date:2026-12-22"),
                qualityScore = 90,
                sourcePackage = "com.android.mms",
                sourceAppName = "信息",
                occurrenceCount = 2,
                createdAt = 1_700_000_000_000L,
                lastSeenAt = 1_700_000_050_000L,
                learnedDate = "2026-12-22",
                keyPhrases = listOf("ready to", "pick up"),
                learningSource = "L2_CLOUDFLARE_RELAY"
            )
        )

        val bundle = EveningReviewFormatter.fromCorpusItems(
            date = "2026-12-22",
            items = items,
            generatedAtIso = "2026-12-22T20:00:00Z"
        )
        assertEquals(1, bundle.items.size)
        assertEquals("SMS", bundle.items[0].sourceApp)
        assertEquals("2026-12-22", bundle.items[0].date)
        assertEquals(listOf("ready to", "pick up"), bundle.items[0].keyPhrases)

        val json = JSONObject(EveningReviewFormatter.formatJson(bundle))
        assertEquals("2026-12-22", json.getString("date"))
        assertEquals(1, json.getInt("count"))
        val first = json.getJSONArray("items").getJSONObject(0)
        assertEquals("Your package is ready to pick up.", first.getString("englishSentence"))
        assertEquals("SMS", first.getString("sourceApp"))
        assertEquals(2, first.getJSONArray("keyPhrases").length())

        val vocalLabArr = JSONArray(EveningReviewFormatter.formatVocalLabJson(bundle))
        assertEquals(1, vocalLabArr.length())
        assertEquals("Your package is ready to pick up.", vocalLabArr.getJSONObject(0).getString("englishText"))

        val md = EveningReviewFormatter.formatMarkdown(bundle)
        assertTrue(md.contains("# Evening English Review (2026-12-22)"))
        assertTrue(md.contains("Your package is ready to pick up."))
        assertTrue(md.contains("`pick up`"))
        assertTrue(md.contains("SMS"))
    }
}
