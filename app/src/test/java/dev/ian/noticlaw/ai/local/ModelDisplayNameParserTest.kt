package dev.ian.noticlaw.ai.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class ModelDisplayNameParserTest {

    @Test
    fun parsesFriendlyModelNamesFromCommonFilenames() {
        assertEquals(
            "Qwen3-1.7B",
            ModelDisplayNameParser.parseFromFileName("Qwen3-1.7B_int4_ekv1280.litertlm")
        )
        assertEquals(
            "Qwen3-1.7B",
            ModelDisplayNameParser.parseFromFileName("qwen3_1.7b_q4_k_m.litertlm")
        )
        assertEquals(
            "Qwen2.5-1.5B",
            ModelDisplayNameParser.parseFromFileName("Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.litertlm")
        )
        assertEquals(
            "Gemma-3n-E2B",
            ModelDisplayNameParser.parseFromFileName("gemma-3n-E2B-it-int4.litertlm")
        )
        assertEquals(
            "Gemma3-1B",
            ModelDisplayNameParser.parseFromFileName("gemma3-1b-it-int4.litertlm")
        )
        assertEquals(
            "Llama-3.2-1B",
            ModelDisplayNameParser.parseFromFileName("Llama-3.2-1B-Instruct_q4.litertlm")
        )
        assertEquals(
            "Qwen3-1.7B",
            ModelDisplayNameParser.parseFromFileName("primary:Download/Qwen3-1.7B-int4.litertlm")
        )
    }

    @Test
    fun ignoresContentAddressedHashFilenamesAndBlanks() {
        val hashName = "noticlaw-${"a".repeat(64)}.litertlm"
        assertNull(ModelDisplayNameParser.parseFromFileName(hashName))
        assertNull(ModelDisplayNameParser.parseFromFileName(""))
        assertNull(ModelDisplayNameParser.parseFromFileName("   "))
        assertNull(ModelDisplayNameParser.parseFromFileName(null))
    }

    @Test
    fun formatsSettingsSummaryWithFriendlyNameAndSizeWithoutHash() {
        val sha = "b".repeat(64)
        val file = File("noticlaw-$sha.litertlm")
        val sizeBytes = (1.47 * 1024 * 1024 * 1024).toLong()

        val withFriendlyName = LocalModelInfo(
            file = file,
            sizeBytes = sizeBytes,
            sha256 = sha,
            displayName = "Qwen3-1.7B",
            originalFileName = "Qwen3-1.7B_int4_ekv1280.litertlm"
        )
        val summary = ModelDisplayNameParser.formatSummary(withFriendlyName, fallbackLabel = "Local model")
        assertEquals("Qwen3-1.7B · 1.47 GB", summary)
        assertFalse(summary.contains(sha.take(8)))

        val legacyWithoutName = LocalModelInfo(
            file = file,
            sizeBytes = 512L * 1024L * 1024L,
            sha256 = sha,
            displayName = null
        )
        val fallbackSummary = ModelDisplayNameParser.formatSummary(legacyWithoutName, fallbackLabel = "Local model")
        assertEquals("Local model · 512.0 MB", fallbackSummary)
        assertFalse(fallbackSummary.contains(sha.take(8)))
    }
}
