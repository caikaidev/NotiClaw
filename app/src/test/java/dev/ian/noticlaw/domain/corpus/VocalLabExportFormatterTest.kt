package dev.ian.noticlaw.domain.corpus

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VocalLabExportFormatterTest {

    private val completeItem = CorpusItem(
        id = 1L,
        text = "我这边已经更新了最新进度，等你有空的时候可以看一下吗？",
        titleZh = "汇报进度",
        englishText = "I've updated the latest progress on my end. Could you take a look when you have a moment?",
        vocalLabLevel = VocalLabLevel.WORK,
        ipaUs = "/aɪv ˈʌpdeɪtɪd ðə ˈleɪtɪst ˈprɑːɡres ɑːn maɪ end/",
        ipaUk = "/aɪv ˈʌpdeɪtɪd ðə ˈleɪtɪst ˈprəʊɡres ɒn maɪ end/",
        focusHintZh = "注意 latest 和 progress 的重音，could you 自然连读成 /kʊdʒu/。",
        chunks = listOf(
            "I've updated",
            "the latest progress",
            "on my end.",
            "Could you take a look",
            "when you have a moment?"
        ),
        fingerprint = "我这边已经更新了最新进度等你有空的时候可以看一下吗",
        category = CorpusCategory.WORK_OFFICE,
        difficulty = CorpusDifficulty.MEDIUM,
        style = CorpusStyle.QUESTION,
        status = CorpusStatus.APPROVED,
        cjkCharCount = 24,
        estimatedDurationSec = 5.9,
        tags = listOf("zh-CN", "work_office", "medium", "question", "vocal_ready"),
        qualityScore = 95,
        sourcePackage = "com.example.work",
        sourceAppName = "DemoWork",
        occurrenceCount = 2,
        createdAt = 1_700_000_000_000L,
        lastSeenAt = 1_700_000_100_000L
    )

    private val minimalItem = CorpusItem(
        id = 2L,
        text = "我晚点给你回电话。",
        titleZh = "晚点回电",
        englishText = "I'll call you back later.",
        vocalLabLevel = VocalLabLevel.IMPORTED,
        ipaUs = null,
        ipaUk = null,
        focusHintZh = null,
        chunks = listOf("I'll call", "you back later"), // missing trailing period -> invalid
        fingerprint = "我晚点给你回电话",
        category = CorpusCategory.DAILY_CHAT,
        difficulty = CorpusDifficulty.SHORT,
        style = CorpusStyle.STATEMENT,
        status = CorpusStatus.APPROVED,
        cjkCharCount = 8,
        estimatedDurationSec = 1.9,
        tags = listOf("zh-CN", "daily_chat", "short", "statement", "vocal_ready"),
        qualityScore = 90,
        sourcePackage = "com.example.chat",
        sourceAppName = "DemoChat",
        occurrenceCount = 1,
        createdAt = 1_700_000_200_000L,
        lastSeenAt = 1_700_000_200_000L
    )

    private val duplicateEnglishItem = minimalItem.copy(
        id = 3L,
        englishText = "  I'll call you back later.  "
    )

    private val untranslatedItem = CorpusItem(
        id = 4L,
        text = "明天下午一起去喝咖啡吧。",
        titleZh = "明天喝咖啡",
        englishText = null,
        vocalLabLevel = VocalLabLevel.IMPORTED,
        ipaUs = null,
        ipaUk = null,
        focusHintZh = null,
        chunks = emptyList(),
        fingerprint = "明天下午一起去喝咖啡吧",
        category = CorpusCategory.DAILY_CHAT,
        difficulty = CorpusDifficulty.SHORT,
        style = CorpusStyle.STATEMENT,
        status = CorpusStatus.PENDING,
        cjkCharCount = 11,
        estimatedDurationSec = 2.6,
        tags = listOf("zh-CN", "daily_chat", "short", "statement", "vocal_ready"),
        qualityScore = 85,
        sourcePackage = "com.example.chat",
        sourceAppName = "DemoChat",
        occurrenceCount = 1,
        createdAt = 1_700_000_300_000L,
        lastSeenAt = 1_700_000_300_000L
    )

    @Test
    fun buildsExportPlanWithVocalLabDeduplicationAndMissingCounts() {
        val plan = VocalLabExportFormatter.buildVocalLabExportPlan(
            items = listOf(completeItem, minimalItem, duplicateEnglishItem, untranslatedItem),
            includeId = true,
            includeLevel = false
        )

        assertEquals(2, plan.phrases.size)
        assertEquals(1, plan.missingEnglishCount)
        assertEquals(1, plan.duplicateEnglishCount)

        val first = plan.phrases[0]
        assertEquals("nc_0001", first.id)
        assertEquals("汇报进度", first.titleZh)
        assertEquals(VocalLabLevel.IMPORTED, first.level)
        assertEquals(5, first.chunks.size)

        val second = plan.phrases[1]
        assertEquals("nc_0002", second.id)
        assertTrue("Invalid chunks missing punctuation should be omitted", second.chunks.isEmpty())
    }

    @Test
    fun formatsExactTopLevelJsonArrayMatchingVocalLabSpec() {
        val jsonDefault = VocalLabExportFormatter.formatVocalLabJsonFromItems(
            items = listOf(completeItem, minimalItem),
            includeId = true,
            includeLevel = false
        )
        val array = JSONArray(jsonDefault)
        assertEquals(2, array.length())

        val first = array.getJSONObject(0)
        assertEquals("nc_0001", first.getString("id"))
        assertEquals("汇报进度", first.getString("titleZh"))
        assertEquals(completeItem.englishText, first.getString("englishText"))
        assertEquals(completeItem.text, first.getString("chineseMeaning"))
        assertFalse("level should be omitted when includeLevel=false", first.has("level"))
        assertEquals(completeItem.ipaUs, first.getString("ipaUs"))
        assertEquals(completeItem.ipaUk, first.getString("ipaUk"))
        assertEquals(completeItem.focusHintZh, first.getString("focusHintZh"))
        val chunksJson = first.getJSONArray("chunks")
        assertEquals(5, chunksJson.length())
        val rejoined = (0 until chunksJson.length()).joinToString(" ") { chunksJson.getString(it) }
        assertEquals(completeItem.englishText, rejoined)

        val second = array.getJSONObject(1)
        assertEquals("晚点回电", second.getString("titleZh"))
        assertEquals("I'll call you back later.", second.getString("englishText"))
        assertEquals("我晚点给你回电话。", second.getString("chineseMeaning"))
        assertFalse(second.has("level"))
        assertFalse(second.has("ipaUs"))
        assertFalse(second.has("ipaUk"))
        assertFalse(second.has("focusHintZh"))
        assertFalse(second.has("chunks"))

        val jsonWithLevel = VocalLabExportFormatter.formatVocalLabJsonFromItems(
            items = listOf(completeItem, minimalItem),
            includeId = false,
            includeLevel = true
        )
        val arrayWithLevel = JSONArray(jsonWithLevel)
        assertFalse(arrayWithLevel.getJSONObject(0).has("id"))
        assertEquals("WORK", arrayWithLevel.getJSONObject(0).getString("level"))
        assertEquals("DAILY", arrayWithLevel.getJSONObject(1).getString("level"))
    }

    @Test
    fun validatesChunksStrictMatchIncludingPunctuation() {
        val valid = VocalLabExportFormatter.validatedChunks(
            englishText = "Could you share the slides after the meeting?",
            chunks = listOf("Could you share", "the slides", "after the meeting?")
        )
        assertEquals(listOf("Could you share", "the slides", "after the meeting?"), valid)

        val missingPunctuation = VocalLabExportFormatter.validatedChunks(
            englishText = "Could you share the slides after the meeting?",
            chunks = listOf("Could you share", "the slides", "after the meeting")
        )
        assertTrue(missingPunctuation.isEmpty())

        val singleChunk = VocalLabExportFormatter.validatedChunks(
            englishText = "Hello world.",
            chunks = listOf("Hello world.")
        )
        assertTrue(singleChunk.isEmpty())
    }

    @Test
    fun parsesVocalLabArrayWrapperAndFencedModelOutput() {
        val wrappedWithThink = """
            <think>Drafting VocalLab phrases...</think>
            ```json
            {
              "phrases": [
                {
                  "id": "my_001",
                  "titleZh": "晚点回电",
                  "englishText": "I'll call you back later.",
                  "chineseMeaning": "我晚点给你回电话。",
                  "level": "DAILY",
                  "ipaUs": "/aɪl kɔːl juː bæk ˈleɪtər/",
                  "focusHintZh": "注意 call you 的连读。",
                  "chunks": ["I'll call you", "back later."]
                },
                {
                  "titleZh": "标点不一致",
                  "englishText": "Sounds good to me!",
                  "chineseMeaning": "我觉得挺好的！",
                  "chunks": ["Sounds good", "to me"]
                }
              ]
            }
            ```
        """.trimIndent()

        val parsed = VocalLabExportFormatter.parseVocalLabJson(wrappedWithThink)
        assertEquals(2, parsed.size)
        assertEquals("my_001", parsed[0].id)
        assertEquals("晚点回电", parsed[0].titleZh)
        assertEquals(VocalLabLevel.DAILY, parsed[0].level)
        assertEquals(listOf("I'll call you", "back later."), parsed[0].chunks)

        assertEquals("标点不一致", parsed[1].titleZh)
        assertEquals(VocalLabLevel.IMPORTED, parsed[1].level)
        assertTrue("Mismatched chunks must be dropped during parse", parsed[1].chunks.isEmpty())
    }

    @Test
    fun buildsConversionPromptAndEncodesChunks() {
        val prompt = VocalLabExportFormatter.buildConversionPrompt(
            listOf("我晚点给你回电话。", "今天天气很不错。")
        )
        assertTrue(prompt.contains("englishText"))
        assertTrue(prompt.contains("chineseMeaning"))
        assertTrue(prompt.contains("chunks"))
        assertTrue(prompt.contains("1. 我晚点给你回电话。"))
        assertTrue(prompt.contains("2. 今天天气很不错。"))

        val encoded = VocalLabExportFormatter.encodeChunksJson(listOf("I'll call", "you later."))
        assertEquals(listOf("I'll call", "you later."), VocalLabExportFormatter.decodeChunksJson(encoded))
    }

    @Test
    fun formatsCsvAndPlainText() {
        val csv = VocalLabExportFormatter.formatCsv(listOf(completeItem, untranslatedItem))
        assertTrue(csv.startsWith('\uFEFF'))
        val lines = csv.removePrefix("\uFEFF").trim().lines()
        assertEquals(3, lines.size)
        assertTrue(lines[0].contains("\"englishText\""))
        assertTrue(lines[0].contains("\"chineseMeaning\""))
        assertTrue(lines[1].contains("汇报进度"))

        val flat = VocalLabExportFormatter.formatPlainText(listOf(completeItem, untranslatedItem), groupedByCategory = false)
        assertEquals(2, flat.trim().lines().size)
        assertTrue(flat.contains("\t"))

        val grouped = VocalLabExportFormatter.formatPlainText(listOf(completeItem, untranslatedItem), groupedByCategory = true)
        assertTrue(grouped.contains("# 职场沟通 (work_office, 1)"))
        assertTrue(grouped.contains("# 日常对话 (daily_chat, 1)"))
    }
}
