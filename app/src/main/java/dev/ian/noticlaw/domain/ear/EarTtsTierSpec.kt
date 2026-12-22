package dev.ian.noticlaw.domain.ear

enum class TtsModelTier {
    LIGHTWEIGHT,
    FLAGSHIP
}

data class TtsVoicePreset(
    val speakerId: Int,
    val voiceKey: String,
    val displayName: String,
    val accentTag: String,
    val licenseName: String
)

data class TtsLexiconSpec(
    val fileName: String,
    val downloadUrl: String,
    val sha256: String,
    val approximateBytes: Long,
    val licenseName: String,
    val sourceAttribution: String
)

data class TtsModelPackSpec(
    val packId: String,
    val tier: TtsModelTier,
    val displayName: String,
    val version: String,
    val archiveFileName: String,
    val downloadUrl: String,
    val archiveSha256: String,
    val approximateDownloadBytes: Long,
    val approximateRamMb: Int,
    val modelFileName: String,
    val voicesFileName: String,
    val tokensFileName: String,
    val usesKittenConfig: Boolean,
    val defaultSpeakerId: Int,
    val voices: List<TtsVoicePreset>,
    val licenseName: String,
    val upstreamRepoUrl: String,
    val idleReleaseMillis: Long,
    val recommendedMinRamGb: Int
) {
    fun resolveSpeakerId(requested: Int): Int =
        voices.firstOrNull { it.speakerId == requested }?.speakerId ?: defaultSpeakerId

    fun voiceFor(speakerId: Int): TtsVoicePreset =
        voices.firstOrNull { it.speakerId == speakerId }
            ?: voices.first { it.speakerId == defaultSpeakerId }
}

/**
 * Curated commercial-safe on-device English TTS model catalog for sherpa-onnx v2.0.4+.
 *
 * Every model, voice embedding, and pronunciation lexicon listed here is explicitly
 * Apache-2.0 licensed for commercial use and redistribution (no CC-BY-NC or research-only
 * Piper voices such as lessac/ryan/hfc_female/amy).
 */
object EarTtsCatalog {
    const val SHERPA_ONNX_VERSION = "2.0.4"
    const val DEFAULT_NUM_THREADS = 2
    const val ASSET_PACK_ROOT = "tts"
    const val SHARED_ASSET_DIR = "shared"

    val US_ENGLISH_LEXICON = TtsLexiconSpec(
        fileName = "lexicon-en-us.txt",
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/lexicon-en-us.txt",
        sha256 = "8b67ae549a465eee78f92ecb74644ad90c3c58ce65f19c68baf85878a10ef73a",
        approximateBytes = 6_305_773L,
        licenseName = "Apache-2.0",
        sourceAttribution = "Derived from hexgrad/misaki (Apache-2.0), distributed by k2-fsa/sherpa-onnx"
    )

    val LIGHTWEIGHT = TtsModelPackSpec(
        packId = "kitten-nano-en-v0_8-int8",
        tier = TtsModelTier.LIGHTWEIGHT,
        displayName = "KittenTTS Nano INT8",
        version = "0.8-int8",
        archiveFileName = "kitten-nano-en-v0_8-int8.tar.bz2",
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kitten-nano-en-v0_8-int8.tar.bz2",
        archiveSha256 = "6fa5be852612ce761094ba74ee6123b4fc4acfefa79bf64dc63acae4a83af2fd",
        approximateDownloadBytes = 31_220_690L,
        approximateRamMb = 180,
        modelFileName = "model.int8.onnx",
        voicesFileName = "voices.bin",
        tokensFileName = "tokens.txt",
        usesKittenConfig = true,
        defaultSpeakerId = 1,
        voices = listOf(
            TtsVoicePreset(1, "expr-voice-2-f", "Bella", "US", "Apache-2.0"),
            TtsVoicePreset(0, "expr-voice-2-m", "Liam", "US", "Apache-2.0"),
            TtsVoicePreset(3, "expr-voice-3-f", "Clara", "US", "Apache-2.0"),
            TtsVoicePreset(2, "expr-voice-3-m", "Noah", "US", "Apache-2.0"),
            TtsVoicePreset(5, "expr-voice-4-f", "Maya", "US", "Apache-2.0"),
            TtsVoicePreset(4, "expr-voice-4-m", "Owen", "US", "Apache-2.0")
        ),
        licenseName = "Apache-2.0",
        upstreamRepoUrl = "https://huggingface.co/KittenML/kitten-tts-nano-0.8-int8",
        idleReleaseMillis = 180_000L, // 3 minutes idle auto-release
        recommendedMinRamGb = 6
    )

    val FLAGSHIP = TtsModelPackSpec(
        packId = "kokoro-int8-en-v0_19",
        tier = TtsModelTier.FLAGSHIP,
        displayName = "Kokoro-82M INT8",
        version = "0.19-int8",
        archiveFileName = "kokoro-int8-en-v0_19.tar.bz2",
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-en-v0_19.tar.bz2",
        archiveSha256 = "c9f0dd393615805b0bab050c340834d5e684e732aec91c0e860cd30e982c08bd",
        approximateDownloadBytes = 103_248_205L,
        approximateRamMb = 780,
        modelFileName = "model.int8.onnx",
        voicesFileName = "voices.bin",
        tokensFileName = "tokens.txt",
        usesKittenConfig = false,
        defaultSpeakerId = 1,
        voices = listOf(
            TtsVoicePreset(1, "af_bella", "Bella", "US", "Apache-2.0"),
            TtsVoicePreset(3, "af_sarah", "Sarah", "US", "Apache-2.0"),
            TtsVoicePreset(6, "am_michael", "Michael", "US", "Apache-2.0"),
            TtsVoicePreset(7, "bf_emma", "Emma", "UK", "Apache-2.0"),
            TtsVoicePreset(9, "bm_george", "George", "UK", "Apache-2.0")
        ),
        licenseName = "Apache-2.0",
        upstreamRepoUrl = "https://huggingface.co/hexgrad/Kokoro-82M",
        idleReleaseMillis = 120_000L, // 2 minutes idle auto-release (~780MB RAM)
        recommendedMinRamGb = 12
    )

    fun specFor(tier: TtsModelTier): TtsModelPackSpec = when (tier) {
        TtsModelTier.LIGHTWEIGHT -> LIGHTWEIGHT
        TtsModelTier.FLAGSHIP -> FLAGSHIP
    }

    fun allSpecs(): List<TtsModelPackSpec> = listOf(LIGHTWEIGHT, FLAGSHIP)
}
