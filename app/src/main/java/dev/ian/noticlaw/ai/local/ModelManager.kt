package dev.ian.noticlaw.ai.local

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.edit
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale

data class LocalModelInfo(
    val file: File,
    val sizeBytes: Long,
    val sha256: String,
    val displayName: String? = null,
    val originalFileName: String? = null
)

/**
 * Parses a human-friendly model name (e.g. `Qwen3-1.7B`) from an imported filename
 * and formats compact model summaries for Settings and Home subtitles without exposing
 * internal content-addressed hashes.
 */
object ModelDisplayNameParser {
    private val KNOWN_EXTENSIONS = listOf(
        ".litertlm",
        ".tflite",
        ".task",
        ".gguf",
        ".onnx",
        ".bin"
    )
    private val MULTI_TOKEN_SUFFIXES = listOf(
        "multi-prefill-seq",
        "multi_prefill_seq",
        "dynamic-wi4-afp32",
        "dynamic_wi4_afp32",
        "dynamic-int4",
        "dynamic_int4",
        "dynamic-int8",
        "dynamic_int8",
        "wi4-afp32",
        "wi4_afp32",
        "q4-k-m",
        "q4_k_m",
        "q4-k-s",
        "q4_k_s",
        "q5-k-m",
        "q5_k_m",
        "q5-k-s",
        "q5_k_s",
        "q6-k",
        "q6_k",
        "q8-0",
        "q8_0",
        "q4-0",
        "q4_0",
        "iq4-xs",
        "iq4_xs"
    )
    private val SINGLE_TOKEN_SUFFIXES = setOf(
        "int4", "int8", "fp16", "fp32", "bf16", "f16", "f32",
        "q4", "q5", "q6", "q8", "w4a16", "w8a16", "w8a8",
        "instruct", "it", "chat", "base", "hf", "gguf",
        "litert", "litertlm", "tflite", "mediapipe", "mobile", "android",
        "gpu", "cpu", "npu", "prefill", "sym", "asym"
    )
    private val TECHNICAL_TOKEN_REGEX = Regex(
        "^(?:ekv|kv|seq|ctx|block|grp|group|g|bits?)\\d+$",
        RegexOption.IGNORE_CASE
    )
    private val PARAM_SIZE_REGEX = Regex(
        "^([eE]?)(\\d+(?:\\.\\d+)?)([bBmM])$"
    )
    private val BRAND_PREFIXES = listOf(
        "deepseek" to "DeepSeek",
        "tinyllama" to "TinyLlama",
        "internlm" to "InternLM",
        "minicpm" to "MiniCPM",
        "smollm" to "SmolLM",
        "mistral" to "Mistral",
        "qwen" to "Qwen",
        "gemma" to "Gemma",
        "llama" to "Llama",
        "phi" to "Phi",
        "yi" to "Yi"
    )

    fun parseFromFileName(rawFileName: String?): String? {
        val raw = rawFileName?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val baseName = raw
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .substringAfterLast(':')
            .trim()
        if (baseName.isEmpty()) return null
        if (ModelInfoCache.sha256FromFileName(baseName) != null) return null

        var stem = baseName
        for (ext in KNOWN_EXTENSIONS) {
            if (stem.endsWith(ext, ignoreCase = true)) {
                stem = stem.dropLast(ext.length)
                break
            }
        }
        stem = stem.trim().trimEnd('-', '_', ' ')
        if (stem.isEmpty()) return null

        // Strip compound quantization/runtime suffixes first.
        var normalized = stem
        for (compound in MULTI_TOKEN_SUFFIXES) {
            normalized = normalized.replace(
                Regex("(?:^|[-_\\s])${Regex.escape(compound)}(?=$|[-_\\s])", RegexOption.IGNORE_CASE),
                ""
            )
        }

        val rawTokens = normalized.split(Regex("[-_\\s]+")).filter(String::isNotBlank)
        if (rawTokens.isEmpty()) return null

        val keptTokens = rawTokens.toMutableList()
        while (keptTokens.size > 1 && isTechnicalSuffix(keptTokens.last())) {
            keptTokens.removeAt(keptTokens.lastIndex)
        }

        // Also drop embedded technical tokens that sit before remaining suffixes (e.g. Qwen2.5-1.5B-Instruct-q8).
        val cleaned = keptTokens.filterIndexed { index, token ->
            index == 0 || !isTechnicalSuffix(token)
        }.ifEmpty { keptTokens }

        val formatted = cleaned.joinToString("-") { formatToken(it) }
            .trim('-')
            .take(MAX_DISPLAY_NAME_CHARS)
        return formatted.takeIf(String::isNotBlank)
    }

    fun formatSize(bytes: Long): String {
        val safeBytes = bytes.coerceAtLeast(0L)
        val mib = safeBytes / (1024.0 * 1024.0)
        return if (mib >= 1024.0) {
            String.format(Locale.US, "%.2f GB", mib / 1024.0)
        } else {
            String.format(Locale.US, "%.1f MB", mib)
        }
    }

    fun formatSummary(info: LocalModelInfo, fallbackLabel: String): String {
        val name = info.displayName?.takeIf(String::isNotBlank) ?: fallbackLabel
        return "$name · ${formatSize(info.sizeBytes)}"
    }

    private fun isTechnicalSuffix(token: String): Boolean {
        val lower = token.lowercase(Locale.ROOT)
        return lower in SINGLE_TOKEN_SUFFIXES || TECHNICAL_TOKEN_REGEX.matches(lower)
    }

    private fun formatToken(token: String): String {
        PARAM_SIZE_REGEX.matchEntire(token)?.let { match ->
            val prefix = match.groupValues[1].uppercase(Locale.ROOT)
            val number = match.groupValues[2]
            val unit = match.groupValues[3].uppercase(Locale.ROOT)
            return "$prefix$number$unit"
        }
        val lower = token.lowercase(Locale.ROOT)
        for ((prefix, canonical) in BRAND_PREFIXES) {
            if (lower == prefix) return canonical
            if (lower.startsWith(prefix)) {
                val remainder = token.substring(prefix.length)
                if (remainder.isNotEmpty() && (remainder[0].isDigit() || remainder[0] == '.')) {
                    return canonical + remainder
                }
            }
        }
        return token
    }

    private const val MAX_DISPLAY_NAME_CHARS = 48
}

/**
 * Remembers the digest of the active model so it is computed at most once per file.
 * Hashing a multi-gigabyte model takes seconds, far too long for the UI thread or
 * for every inference call.
 */
class ModelInfoCache(
    private val hasher: (File) -> String
) {
    private data class Key(val path: String, val length: Long, val lastModified: Long)

    private var cached: Pair<Key, LocalModelInfo>? = null

    @Synchronized
    fun infoFor(file: File): LocalModelInfo {
        val key = Key(file.absolutePath, file.length(), file.lastModified())
        cached?.takeIf { it.first == key }?.let { return it.second }
        val sha256 = sha256FromFileName(file.name) ?: hasher(file)
        val parsedName = ModelDisplayNameParser.parseFromFileName(file.name)
        return LocalModelInfo(
            file = file,
            sizeBytes = key.length,
            sha256 = sha256,
            displayName = parsedName,
            originalFileName = parsedName?.let { file.name }
        ).also { cached = key to it }
    }

    @Synchronized
    fun remember(info: LocalModelInfo) {
        cached = Key(info.file.absolutePath, info.file.length(), info.file.lastModified()) to info
    }

    companion object {
        private val CONTENT_ADDRESSED_NAME = Regex("^noticlaw-([0-9a-f]{64})\\.litertlm$")

        /** Imported models are stored under their own digest, so the name already carries it. */
        fun sha256FromFileName(name: String): String? =
            CONTENT_ADDRESSED_NAME.matchEntire(name)?.groupValues?.get(1)
    }
}

class ModelManager(
    private val context: Context
) {
    private val modelsDirectory = File(context.filesDir, MODELS_DIRECTORY)
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val infoCache = ModelInfoCache { it.sha256() }

    /** Cheap check with no file hashing; safe on any thread that may touch preferences. */
    fun hasActiveModel(): Boolean = activeModelFile() != null

    fun activeModel(): LocalModelInfo? {
        val file = activeModelFile() ?: return null
        val base = infoCache.infoFor(file)
        val storedDisplayName = preferences.getString(displayNameKey(base.sha256), null)
            ?.takeIf(String::isNotBlank)
        val storedOriginalName = preferences.getString(originalNameKey(base.sha256), null)
            ?.takeIf(String::isNotBlank)
        val resolvedDisplayName = storedDisplayName
            ?: ModelDisplayNameParser.parseFromFileName(storedOriginalName)
            ?: base.displayName
        val resolvedOriginalName = storedOriginalName ?: base.originalFileName
        return if (
            resolvedDisplayName == base.displayName &&
            resolvedOriginalName == base.originalFileName
        ) {
            base
        } else {
            base.copy(
                displayName = resolvedDisplayName,
                originalFileName = resolvedOriginalName
            ).also(infoCache::remember)
        }
    }

    private fun activeModelFile(): File? {
        val fileName = preferences.getString(KEY_ACTIVE_MODEL, null) ?: return null
        return File(modelsDirectory, fileName).takeIf(File::isFile)
    }

    fun importModel(uri: Uri): LocalModelInfo {
        modelsDirectory.mkdirs()
        val originalFileName = resolveOriginalFileName(uri)
        val displayName = ModelDisplayNameParser.parseFromFileName(originalFileName)
        val temporaryFile = File(modelsDirectory, "model.importing")
        val input = requireNotNull(context.contentResolver.openInputStream(uri)) {
            "Unable to open the selected model."
        }
        input.use {
            temporaryFile.outputStream().use { output -> input.copyTo(output) }
        }
        require(temporaryFile.length() > 0) { "The selected model is empty." }

        val sha256 = temporaryFile.sha256()
        val destination = File(modelsDirectory, "noticlaw-$sha256.litertlm")
        if (!destination.exists()) {
            check(temporaryFile.renameTo(destination)) { "Unable to activate the imported model." }
        } else {
            temporaryFile.delete()
        }
        preferences.edit {
            putString(KEY_ACTIVE_MODEL, destination.name)
            if (displayName != null) {
                putString(displayNameKey(sha256), displayName)
            } else {
                remove(displayNameKey(sha256))
            }
            if (originalFileName != null) {
                putString(originalNameKey(sha256), originalFileName)
            } else {
                remove(originalNameKey(sha256))
            }
        }
        return LocalModelInfo(
            file = destination,
            sizeBytes = destination.length(),
            sha256 = sha256,
            displayName = displayName,
            originalFileName = originalFileName
        ).also(infoCache::remember)
    }

    private fun resolveOriginalFileName(uri: Uri): String? {
        val queried = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            }
        }.getOrNull()?.trim()?.takeIf(String::isNotEmpty)
        if (queried != null) return queried
        return uri.lastPathSegment
            ?.substringAfterLast('/')
            ?.substringAfterLast(':')
            ?.trim()
            ?.takeIf(String::isNotEmpty)
    }

    private fun File.sha256(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(this).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) {
                    break
                }
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun displayNameKey(sha256: String): String = "display_name_$sha256"

    private fun originalNameKey(sha256: String): String = "original_name_$sha256"

    private companion object {
        const val MODELS_DIRECTORY = "models"
        const val PREFERENCES_NAME = "local_model"
        const val KEY_ACTIVE_MODEL = "active_model"
    }
}
