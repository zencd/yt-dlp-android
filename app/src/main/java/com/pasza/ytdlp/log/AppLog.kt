package com.pasza.ytdlp.log

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Tiny append-only file logger shared with the Python side (which appends its
 * own yt-dlp lines to the same file).  The log lives in the app-specific
 * external files directory so it can be pulled with adb or shared from the UI.
 */
object AppLog {
    private const val TAG = "YtDlp"
    private const val MAX_BYTES = 8L * 1024L * 1024L
    private val lock = Any()
    private val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    @Volatile
    private var logFile: File? = null

    fun init(context: Context) {
        synchronized(lock) {
            val root = context.getExternalFilesDir(null) ?: context.filesDir
            val dir = File(root, "logs")
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, "ytdlp-android.log")
            if (file.length() > MAX_BYTES) {
                val old = File(dir, "ytdlp-android.log.1")
                if (old.exists()) old.delete()
                file.renameTo(old)
            }
            logFile = file
        }
        log("APP", "===== yt-dlp Downloads started =====")
    }

    fun file(context: Context): File? {
        logFile?.let { return it }
        val root = context.getExternalFilesDir(null) ?: context.filesDir
        return File(File(root, "logs"), "ytdlp-android.log")
    }

    fun path(context: Context): String = file(context)?.absolutePath ?: ""

    fun d(tag: String, message: String) = log(tag, message)

    fun e(tag: String, message: String, tr: Throwable? = null) {
        log(tag, "$message${tr?.let { "\n" + Log.getStackTraceString(it) } ?: ""}")
    }

    fun log(tag: String, message: String) {
        Log.d(TAG, "[$tag] $message")
        val file = logFile ?: return
        val line = "${timestamp.format(Date())} [$tag] $message\n"
        synchronized(lock) {
            try {
                file.appendText(line)
            } catch (_: Throwable) {
                // Logging must never break a download.
            }
        }
    }
}
