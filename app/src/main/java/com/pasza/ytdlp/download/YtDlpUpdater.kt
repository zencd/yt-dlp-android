package com.pasza.ytdlp.download

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Talks to PyPI with Android's HTTP stack instead of Python's urllib.
 *
 * Python's sockets work for media downloads, but in Chaquopy the PyPI request
 * can stall inside DNS/SSL before yt-dlp ever sees it. HttpURLConnection uses
 * the platform resolver and certificate store, so it fails fast and predictably.
 */
object YtDlpUpdater {
    private const val USER_AGENT = "yt-dlp-android/1.0 (+https://github.com/yt-dlp/yt-dlp)"
    private const val PYPI_JSON_URL = "https://pypi.org/pypi/yt-dlp/json"

    data class Release(
        val version: String,
        val requiresPython: String,
        val wheelUrl: String,
        val wheelName: String,
        val size: Long,
    )

    fun latestRelease(): Release {
        val connection = open(PYPI_JSON_URL)
        val payload = try {
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }

        val meta = JSONObject(payload)
        val info = meta.optJSONObject("info") ?: JSONObject()
        val version = info.optString("version").trim()
        if (version.isEmpty()) error("PyPI did not report a yt-dlp version")

        val wheel = pickWheel(meta.optJSONArray("urls"))
            ?: error("PyPI has no wheel for yt-dlp $version")

        return Release(
            version = version,
            requiresPython = info.optString("requires_python"),
            wheelUrl = wheel.optString("url"),
            wheelName = wheel.optString("filename"),
            size = wheel.optLong("size"),
        )
    }

    /** Download the wheel into the cache dir, reporting whole percentages. */
    fun downloadWheel(
        context: Context,
        release: Release,
        onProgress: (Int) -> Unit,
    ): File {
        val dir = File(context.cacheDir, "ytdlp-update").apply { mkdirs() }
        val target = File(dir, release.wheelName)
        val part = File(dir, "${release.wheelName}.part")
        if (part.exists()) part.delete()

        val connection = open(release.wheelUrl)
        val total = release.size.takeIf { it > 0 } ?: connection.contentLengthLong
        var done = 0L
        var lastPercent = -1
        try {
            connection.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        done += read
                        if (total > 0) {
                            val percent = (done * 100 / total).toInt().coerceIn(0, 100)
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(percent)
                            }
                        }
                    }
                }
            }
        } finally {
            connection.disconnect()
        }

        if (total > 0 && done != total) {
            part.delete()
            error("Download incomplete ($done of $total bytes)")
        }
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) {
            part.copyTo(target, overwrite = true)
            part.delete()
        }
        onProgress(100)
        return target
    }

    private fun pickWheel(urls: JSONArray?): JSONObject? {
        if (urls == null) return null
        var fallback: JSONObject? = null
        for (i in 0 until urls.length()) {
            val item = urls.optJSONObject(i) ?: continue
            if (item.optString("packagetype") != "bdist_wheel") continue
            if (item.optString("filename").endsWith("-py3-none-any.whl")) return item
            if (fallback == null) fallback = item
        }
        return fallback
    }

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "*/*")
            connect()
            val code = responseCode
            if (code !in 200..299) {
                val body = errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                disconnect()
                error("HTTP $code from $url${if (body.isNotBlank()) ": ${body.take(200)}" else ""}")
            }
        }

    /** True when the release's `requires_python` is satisfied by the app runtime. */
    fun supportsPython(requires: String, pythonVersion: String): Boolean {
        val required = versionParts(requires).take(2)
        if (required.isEmpty()) return true
        val current = versionParts(pythonVersion).take(2)
        return compare(current, required) >= 0
    }

    fun isNewer(candidate: String, current: String): Boolean =
        compare(versionParts(candidate), versionParts(current)) > 0

    private fun versionParts(value: String): List<Int> =
        Regex("\\d+").findAll(value).mapNotNull { it.value.toIntOrNull() }.take(4).toList()

    private fun compare(a: List<Int>, b: List<Int>): Int {
        val size = maxOf(a.size, b.size)
        for (i in 0 until size) {
            val left = a.getOrElse(i) { 0 }
            val right = b.getOrElse(i) { 0 }
            if (left != right) return left.compareTo(right)
        }
        return 0
    }
}
