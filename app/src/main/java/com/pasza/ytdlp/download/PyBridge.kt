package com.pasza.ytdlp.download

import android.content.Context
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.pasza.ytdlp.log.AppLog
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

data class VersionInfo(
    val ytDlp: String,
    val python: String,
    val implementation: String,
    val source: String = "bundled",
)

data class WorkerResult(
    val status: String,
    val filePath: String? = null,
    val title: String? = null,
    val size: Long = 0L,
    val error: String? = null,
    val outputName: String? = null,
    val outputPath: String? = null,
    val outputUri: String? = null,
) {
    companion object {
        fun parse(raw: String?): WorkerResult {
            if (raw.isNullOrBlank()) return WorkerResult("error", error = "Empty response from yt-dlp")
            return try {
                val o = JSONObject(raw)
                WorkerResult(
                    status = o.optString("status", "error"),
                    filePath = o.optString("filepath", "").ifBlank { null },
                    title = o.optString("title", "").ifBlank { null },
                    size = o.optLong("size", 0L),
                    error = o.optString("error", "").ifBlank { null },
                    outputName = o.optString("outputName", "").ifBlank { null },
                    outputPath = o.optString("outputPath", "").ifBlank { null },
                    outputUri = o.optString("outputUri", "").ifBlank { null },
                )
            } catch (t: Throwable) {
                WorkerResult("error", error = "Bad response from yt-dlp: $raw")
            }
        }
    }
}

/** Java-visible cancellation flag polled by the Python progress hook. */
class PyControl(private val cancelled: AtomicBoolean) {
    @Suppress("unused")
    fun isCancelled(): Boolean = cancelled.get()
}

/** Java-visible progress sink called by Python with a small JSON payload. */
class PyProgress(private val sink: (String) -> Unit) {
    @Suppress("unused")
    fun onProgress(payload: String) {
        sink(payload)
    }
}

/**
 * Java-visible lookup for an already-published file.  Python calls
 * [lookup] with the filename yt-dlp is about to write and gets back JSON with
 * the MediaStore details, or null when the file is not present.
 */
class PyExistingFile(private val context: Context) {
    @Suppress("unused")
    fun lookup(filename: String): String? {
        val existing = FilePublisher.findExisting(context, filename) ?: return null
        return JSONObject().apply {
            put("outputName", existing.displayName)
            put("outputPath", existing.relativePath + existing.displayName)
            put("outputUri", existing.uri.toString())
            put("size", existing.size)
        }.toString()
    }
}

object PyBridge {
    private val startLock = Any()

    @Volatile
    private var pythonReady = false

    @Volatile
    private var cachedVersion: VersionInfo? = null

    @Volatile
    private var updatesActivated = false

    fun updateDir(context: Context): File = File(context.filesDir, "python-updates")

    fun ensurePython(context: Context) {
        if (pythonReady) return
        synchronized(startLock) {
            if (pythonReady) return
            if (!Python.isStarted()) {
                Python.start(AndroidPlatform(context.applicationContext))
            }
            if (!updatesActivated) {
                try {
                    Python.getInstance().getModule("worker")
                        .callAttr("activate_updates", updateDir(context).absolutePath)
                    updatesActivated = true
                } catch (t: Throwable) {
                    AppLog.e("PY", "Could not activate a downloaded yt-dlp update", t)
                }
            }
            pythonReady = true
        }
    }

    fun ffmpegPath(context: Context): String {
        val path = File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        return path.absolutePath
    }

    fun versionInfo(context: Context): VersionInfo? {
        cachedVersion?.let { return it }
        return try {
            ensurePython(context)
            val module = Python.getInstance().getModule("worker")
            val raw = module.callAttr("version_info").toString()
            val o = JSONObject(raw)
            VersionInfo(
                ytDlp = o.optString("ytdlp", "unknown"),
                python = o.optString("python", "unknown"),
                implementation = o.optString("implementation", "CPython"),
                source = o.optString("source", "bundled"),
            ).also {
                cachedVersion = it
                AppLog.d(
                    "PY",
                    "Loaded yt-dlp ${it.ytDlp} (${it.source}) on ${it.implementation} ${it.python}",
                )
            }
        } catch (t: Throwable) {
            AppLog.e("PY", "Could not read yt-dlp version", t)
            null
        }
    }

    fun invalidateVersionCache() {
        cachedVersion = null
    }

    /** Install an already-downloaded yt-dlp wheel. Returns worker JSON. */
    fun installYtDlpWheel(context: Context, wheelPath: String): String {
        ensurePython(context)
        val raw = Python.getInstance().getModule("worker").callAttr(
            "install_ytdlp_wheel",
            updateDir(context).absolutePath,
            wheelPath,
            AppLog.path(context),
        ).toString()
        invalidateVersionCache()
        return raw
    }

    fun download(
        context: Context,
        url: String,
        destDir: String,
        logPath: String,
        control: PyControl,
        progress: PyProgress,
        existing: PyExistingFile,
    ): String {
        ensurePython(context)
        val ffmpeg = ffmpegPath(context)
        if (!File(ffmpeg).exists()) {
            AppLog.e("PY", "ffmpeg binary missing at $ffmpeg")
        }
        val module = Python.getInstance().getModule("worker")
        return module.callAttr(
            "download",
            url,
            destDir,
            logPath,
            ffmpeg,
            control,
            progress,
            existing,
        ).toString()
    }
}
