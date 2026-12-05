package com.pasza.ytdlp.download

import android.content.ContentValues
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.pasza.ytdlp.log.AppLog
import java.io.File
import java.io.IOException

object FilePublisher {

    private const val RELATIVE_DIR = "Download/YTDLP"

    data class Published(
        val displayName: String,
        val relativePath: String,
        val uri: Uri,
        val mimeType: String,
    )

    data class Existing(
        val displayName: String,
        val relativePath: String,
        val uri: Uri,
        val size: Long,
    )

    /**
     * Looks for a finished file with exactly [displayName] in Download/YTDLP.
     * Only entries owned by this app are visible without storage permissions,
     * which is exactly the set of files this app published before.
     */
    fun findExisting(context: Context, displayName: String): Existing? {
        val resolver = context.contentResolver
        val relativePath = Environment.DIRECTORY_DOWNLOADS + "/YTDLP/"
        val projection = arrayOf(
            MediaStore.Downloads._ID,
            MediaStore.Downloads.DISPLAY_NAME,
            MediaStore.Downloads.RELATIVE_PATH,
            MediaStore.Downloads.SIZE,
        )
        val selection =
            "${MediaStore.Downloads.RELATIVE_PATH}=? AND " +
                "${MediaStore.Downloads.DISPLAY_NAME}=? AND " +
                "${MediaStore.Downloads.IS_PENDING}=0"
        val args = arrayOf(relativePath, displayName)
        return resolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            args,
            null,
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val id = cursor.getLong(0)
            Existing(
                displayName = cursor.getString(1) ?: displayName,
                relativePath = cursor.getString(2) ?: relativePath,
                uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id),
                size = cursor.getLong(3),
            )
        }
    }

    fun publish(
        context: Context,
        source: File,
        onProgress: (Float) -> Unit,
    ): Published {
        if (!source.exists() || source.length() == 0L) {
            throw IOException("Downloaded file is missing or empty: ${source.absolutePath}")
        }
        val resolver = context.contentResolver
        val mime = mimeFor(source.name)
        val displayName = uniqueDisplayName(resolver, source.name)
        val relativePath = Environment.DIRECTORY_DOWNLOADS + "/YTDLP/"

        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, displayName)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val uri = resolver.insert(collection, values)
            ?: throw IOException("MediaStore refused to create an entry in $relativePath")

        try {
            val total = source.length().coerceAtLeast(1L)
            var copied = 0L
            var lastReport = 0L
            source.inputStream().use { input ->
                resolver.openOutputStream(uri, "w")?.use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        copied += read
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 250) {
                            lastReport = now
                            onProgress((copied.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                    output.flush()
                } ?: throw IOException("Could not open MediaStore output stream")
            }
            onProgress(1f)
            resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
                null,
                null,
            )
            // MediaStore may rename the file to avoid a collision, so read the
            // name it actually used instead of trusting our requested one.
            val actualName = runCatching {
                resolver.query(
                    uri,
                    arrayOf(MediaStore.Downloads.DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            }.getOrNull() ?: displayName
            AppLog.d("SAVE", "Saved $actualName to $relativePath (${source.length()} bytes)")
            return Published(actualName, relativePath, uri, mime)
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    fun mimeFor(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "mp4", "m4v" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        "avi" -> "video/x-msvideo"
        "flv" -> "video/x-flv"
        "ts" -> "video/mp2t"
        "m4a" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "opus", "ogg", "oga" -> "audio/ogg"
        "wav" -> "audio/wav"
        "aac" -> "audio/aac"
        else -> "application/octet-stream"
    }

    private fun uniqueDisplayName(
        resolver: android.content.ContentResolver,
        original: String,
    ): String {
        val dot = original.lastIndexOf('.')
        val base = if (dot > 0) original.substring(0, dot) else original
        val ext = if (dot > 0) original.substring(dot) else ""
        var candidate = original
        var counter = 1
        while (exists(resolver, candidate)) {
            candidate = "$base ($counter)$ext"
            counter++
        }
        return candidate
    }

    private fun exists(resolver: android.content.ContentResolver, name: String): Boolean {
        val projection = arrayOf(MediaStore.Downloads._ID)
        val selection =
            "${MediaStore.Downloads.RELATIVE_PATH}=? AND ${MediaStore.Downloads.DISPLAY_NAME}=?"
        val args = arrayOf(Environment.DIRECTORY_DOWNLOADS + "/YTDLP/", name)
        return resolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            args,
            null,
        )?.use { it.count > 0 } ?: false
    }
}
