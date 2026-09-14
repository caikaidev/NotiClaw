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

class ModelManager(
    private val context: Context
) {
    private val modelsDirectory = File(context.filesDir, MODELS_DIRECTORY)
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun activeModel(): LocalModelInfo? {
        val fileName = preferences.getString(KEY_ACTIVE_MODEL, null) ?: return null
        val file = File(modelsDirectory, fileName)
        if (!file.isFile) {
            return null
        }
        return LocalModelInfo(file, file.length(), file.sha256())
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
        return LocalModelInfo(destination, destination.length(), sha256)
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
