package dev.ian.noticlaw.diagnostics

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import timber.log.Timber
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Writes development diagnostics to app-private rolling files so failures survive logcat loss
 * and can be included in a support bundle.
 */
class DiagnosticFileTree(
    context: Context,
    private val maxFileBytes: Long = DEFAULT_MAX_FILE_BYTES,
    private val maxArchivedFiles: Int = DEFAULT_MAX_ARCHIVED_FILES
) : Timber.Tree() {
    private val directory = File(context.filesDir, DIRECTORY_NAME)
    private val lock = Any()
    private val timestampFormatter = SimpleDateFormat(
        "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
        Locale.US
    ).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    @SuppressLint("LogNotTimber")
    override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
        if (priority < Log.DEBUG) {
            return
        }

        synchronized(lock) {
            runCatching {
                check(directory.exists() || directory.mkdirs()) {
                    "Could not create diagnostics directory."
                }
                val entry = formatEntry(priority, tag, message, t)
                val activeFile = File(directory, ACTIVE_FILE_NAME)
                if (
                    activeFile.exists() &&
                    activeFile.length() + entry.toByteArray(Charsets.UTF_8).size > maxFileBytes
                ) {
                    rotate()
                }
                activeFile.appendText(entry, Charsets.UTF_8)
            }.onFailure {
                Log.e(TAG, "Failed to persist diagnostic log", it)
            }
        }
    }

    private fun formatEntry(
        priority: Int,
        tag: String?,
        message: String,
        throwable: Throwable?
    ): String = buildString {
        append(timestampFormatter.format(Date()))
        append(" level=")
        append(priorityName(priority))
        append(" tag=")
        append(tag ?: TAG)
        append(" thread=")
        append(Thread.currentThread().name)
        append(" message=")
        append(message)
        append('\n')
        if (throwable != null) {
            append(Log.getStackTraceString(throwable))
            append('\n')
        }
    }

    private fun rotate() {
        File(directory, archiveFileName(maxArchivedFiles)).delete()
        for (index in maxArchivedFiles - 1 downTo 1) {
            val source = File(directory, archiveFileName(index))
            if (source.exists()) {
                source.renameTo(File(directory, archiveFileName(index + 1)))
            }
        }
        val activeFile = File(directory, ACTIVE_FILE_NAME)
        if (activeFile.exists()) {
            activeFile.renameTo(File(directory, archiveFileName(1)))
        }
    }

    private fun archiveFileName(index: Int): String = "noticlaw.$index.log"

    private fun priorityName(priority: Int): String = when (priority) {
        Log.VERBOSE -> "VERBOSE"
        Log.DEBUG -> "DEBUG"
        Log.INFO -> "INFO"
        Log.WARN -> "WARN"
        Log.ERROR -> "ERROR"
        Log.ASSERT -> "ASSERT"
        else -> priority.toString()
    }

    companion object {
        const val DIRECTORY_NAME = "diagnostics"
        const val ACTIVE_FILE_NAME = "noticlaw.log"
        const val DEFAULT_MAX_FILE_BYTES = 5L * 1024 * 1024
        const val DEFAULT_MAX_ARCHIVED_FILES = 4
        private const val TAG = "DiagnosticFileTree"
    }
}
