package dev.ian.noticlaw.corpus

import dev.ian.noticlaw.ai.local.LiteRtEngine
import dev.ian.noticlaw.ai.remote.ChatCompletionRequest
import dev.ian.noticlaw.ai.remote.ChatCompletionTransport
import dev.ian.noticlaw.ai.remote.RemoteAiConfig
import dev.ian.noticlaw.domain.corpus.VocalLabLevel
import dev.ian.noticlaw.privacy.DataEgressPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VocalLabCorpusSynthesizerTest {

    @Test
    fun synthesizesPhrasesUsingLocalFreeformEngine() = runBlocking {
        var freeformCalled = false
        val fakeEngine = object : LiteRtEngine {
            override val isReady: Boolean = true
            override suspend fun generate(prompt: String): String =
                error("Should use generateFreeform instead of notification-constrained generate")

            override suspend fun generateFreeform(prompt: String, maxOutputTokens: Int): String {
                freeformCalled = true
                return """
                    [
                      {
                        "titleZh": "晚点回电",
                        "englishText": "I'll call you back later.",
                        "chineseMeaning": "我晚点给你回电话。",
                        "level": "DAILY",
                        "ipaUs": "/aɪl kɔːl juː bæk ˈleɪtər/",
                        "ipaUk": "/aɪl kɔːl juː bæk ˈleɪtə/",
                        "focusHintZh": "注意 call you 连读自然，later 重音在第一音节。",
                        "chunks": ["I'll call you", "back later."]
                      }
                    ]
                """.trimIndent()
            }
        }
        val unusedTransport = object : ChatCompletionTransport {
            override suspend fun complete(request: ChatCompletionRequest): String {
                error("Remote transport should not be called when remote AI is disabled")
            }
        }

        val synthesizer = VocalLabCorpusSynthesizer(
            localEngine = fakeEngine,
            remoteConfig = MutableStateFlow(RemoteAiConfig()),
            remoteTransport = unusedTransport,
            egressPolicy = DataEgressPolicy(remoteNetworkAllowed = false)
        )

        assertTrue(synthesizer.isModelAvailable)
        val phrases = synthesizer.synthesizeBatch(listOf("我晚点给你回电话。"))
        assertTrue(freeformCalled)
        assertEquals(1, phrases.size)
        assertEquals("晚点回电", phrases[0].titleZh)
        assertEquals("I'll call you back later.", phrases[0].englishText)
        assertEquals(VocalLabLevel.DAILY, phrases[0].level)
        assertEquals(listOf("I'll call you", "back later."), phrases[0].chunks)
    }
}
