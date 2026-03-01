package dev.ian.noticlaw.utils

import android.content.Context
import android.util.Log
import timber.log.Timber
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A custom Timber Tree that writes logs to a local file in the app's external files directory.
 * Useful for debugging notification captures without needing ADB logcat.
 */
class FileLoggingTree(private val context: Context) : Timber.Tree() {

    private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private val dateOnlyFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    
    override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
        // We only care about INFO, WARN, ERROR for file logs
        if (priority < Log.INFO) {
            return
        }

        val logDir = File(context.getExternalFilesDir(null), "logs")
        if (!logDir.exists()) {
            logDir.mkdirs()
        }
        
        // One file per day: noticlaw_logs_2024-03-01.txt
        val today = dateOnlyFormat.format(Date())
        val logFile = File(logDir, "noticlaw_logs_$today.txt")

        // Cap file size roughly (e.g. 5MB), delete if larger to prevent disk bloat
        if (logFile.exists() && logFile.length() > 5 * 1024 * 1024) {
             logFile.delete()
        }

        try {
            val writer = FileWriter(logFile, true)
            val time = dateFormat.format(Date())
            val levelStr = when (priority) {
                Log.INFO -> "INFO"
                Log.WARN -> "WARN"
                Log.ERROR -> "ERROR"
                else -> "MSG"
            }
            
            val finalMessage = if (t != null) {
                "$time [$levelStr] ${tag ?: "NotiClaw"}: $message\n${Log.getStackTraceString(t)}\n"
            } else {
                "$time [$levelStr] ${tag ?: "NotiClaw"}: $message\n"
            }
            
            writer.append(finalMessage)
            writer.flush()
            writer.close()
        } catch (e: Exception) {
            Log.e("FileLoggingTree", "Error writing to log file", e)
        }
    }
}
