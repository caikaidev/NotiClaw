package dev.ian.noticlaw.ai.local

import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

data class LocalModelInfo(
    val file: File,
    val sizeBytes: Long,
    val sha256: String
)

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
        return LocalModelInfo(file, key.length, sha256).also { cached = key to it }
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

    fun activeModel(): LocalModelInfo? = activeModelFile()?.let(infoCache::infoFor)

    private fun activeModelFile(): File? {
        val fileName = preferences.getString(KEY_ACTIVE_MODEL, null) ?: return null
        return File(modelsDirectory, fileName).takeIf(File::isFile)
    }

    fun importModel(uri: Uri): LocalModelInfo {
        modelsDirectory.mkdirs()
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
        }
        return LocalModelInfo(destination, destination.length(), sha256).also(infoCache::remember)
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

    private companion object {
        const val MODELS_DIRECTORY = "models"
        const val PREFERENCES_NAME = "local_model"
        const val KEY_ACTIVE_MODEL = "active_model"
    }
}
