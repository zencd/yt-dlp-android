package com.pasza.ytdlp.data

import org.json.JSONArray
import org.json.JSONObject

enum class JobStatus {
    QUEUED,
    FETCHING,
    DOWNLOADING,
    PROCESSING,
    PAUSED,
    STOPPING,
    COMPLETED,
    FAILED;

    val isActive: Boolean
        get() = this == FETCHING || this == DOWNLOADING || this == PROCESSING || this == STOPPING

    val isRunning: Boolean
        get() = this == FETCHING || this == DOWNLOADING || this == PROCESSING

    val isFinished: Boolean
        get() = this == COMPLETED || this == FAILED
}

data class DownloadJob(
    val id: String,
    val url: String,
    val title: String = "",
    val status: JobStatus = JobStatus.QUEUED,
    val phase: String = "Queued",
    val progress: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSecond: Long = 0L,
    val etaSeconds: Long? = null,
    val message: String = "",
    val error: String? = null,
    val outputName: String? = null,
    val outputUri: String? = null,
    val outputPath: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val autoRetried: Boolean = false,
) {
    val displayTitle: String
        get() = title.ifBlank { url }

    val percent: Int
        get() = progress.coerceIn(0f, 100f).toInt()

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("url", url)
        put("title", title)
        put("status", status.name)
        put("phase", phase)
        put("progress", progress.toDouble())
        put("downloaded", downloadedBytes)
        put("total", totalBytes)
        put("speed", speedBytesPerSecond)
        etaSeconds?.let { put("eta", it) }
        put("message", message)
        error?.let { put("error", it) }
        outputName?.let { put("outputName", it) }
        outputUri?.let { put("outputUri", it) }
        outputPath?.let { put("outputPath", it) }
        put("createdAt", createdAt)
        put("autoRetried", autoRetried)
    }

    companion object {
        fun fromJson(o: JSONObject): DownloadJob = DownloadJob(
            id = o.getString("id"),
            url = o.getString("url"),
            title = o.optString("title", ""),
            status = runCatching { JobStatus.valueOf(o.optString("status", "QUEUED")) }
                .getOrDefault(JobStatus.QUEUED),
            phase = o.optString("phase", ""),
            progress = o.optDouble("progress", 0.0).toFloat(),
            downloadedBytes = o.optLong("downloaded", 0L),
            totalBytes = o.optLong("total", 0L),
            speedBytesPerSecond = o.optLong("speed", 0L),
            etaSeconds = if (o.has("eta")) o.optLong("eta") else null,
            message = o.optString("message", ""),
            error = o.optString("error", "").ifBlank { null },
            outputName = o.optString("outputName", "").ifBlank { null },
            outputUri = o.optString("outputUri", "").ifBlank { null },
            outputPath = o.optString("outputPath", "").ifBlank { null },
            createdAt = o.optLong("createdAt", System.currentTimeMillis()),
            autoRetried = o.optBoolean("autoRetried", false),
        )
    }
}

fun List<DownloadJob>.toJsonArray(): JSONArray = JSONArray().also { array ->
    forEach { array.put(it.toJson()) }
}
