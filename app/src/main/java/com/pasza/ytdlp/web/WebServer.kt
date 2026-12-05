package com.pasza.ytdlp.web

import com.pasza.ytdlp.data.JobStatus
import com.pasza.ytdlp.data.toJsonArray
import com.pasza.ytdlp.download.DownloadEngine
import com.pasza.ytdlp.download.EnqueueResult
import com.pasza.ytdlp.log.AppLog
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Tiny HTTP/1.1 server for the local REST API.
 *
 * It deliberately supports only the small subset of HTTP used by the API:
 * one request per connection, Content-Length bodies, and JSON responses.
 * Requests are handled on a small fixed thread pool.
 */
class WebServer(
    private val port: Int,
    private val engine: DownloadEngine,
    private val passwordProvider: () -> String,
) {
    private companion object {
        const val MAX_BODY_BYTES = 64 * 1024
        const val MAX_HEADER_BYTES = 8 * 1024
        const val MAX_HEADERS = 100
        const val SOCKET_TIMEOUT_MS = 10_000
        val JOB_ACTION = Regex("""^/api/downloads/([^/]+)/(start|pause|stop)$""")
    }

    @Volatile
    private var running = false

    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val clients = Executors.newFixedThreadPool(4)

    fun start() {
        if (running) return
        val socket = ServerSocket()
        socket.reuseAddress = true
        socket.bind(InetSocketAddress("0.0.0.0", port))
        serverSocket = socket
        running = true
        acceptThread = thread(name = "web-server", isDaemon = true) {
            while (running) {
                val client = try {
                    socket.accept()
                } catch (t: Throwable) {
                    if (running) AppLog.e("WEB", "Accept failed", t)
                    break
                }
                try {
                    clients.execute {
                        try {
                            handle(client)
                        } catch (t: Throwable) {
                            AppLog.e("WEB", "Request failed", t)
                        }
                    }
                } catch (t: Throwable) {
                    runCatching { client.close() }
                    if (running) AppLog.e("WEB", "Could not dispatch request", t)
                }
            }
        }
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptThread = null
        clients.shutdownNow()
    }

    private fun handle(socket: Socket) {
        socket.use { s ->
            s.soTimeout = SOCKET_TIMEOUT_MS
            val input = BufferedInputStream(s.getInputStream())
            val output = s.getOutputStream()

            val request = try {
                readRequest(input)
            } catch (_: PayloadTooLarge) {
                writeResponse(output, Response(413, errorJson("request body too large")))
                return
            } catch (t: Throwable) {
                AppLog.e("WEB", "Bad request", t)
                writeResponse(output, Response(400, errorJson("bad request")))
                return
            }

            val response = try {
                route(request)
            } catch (t: Throwable) {
                AppLog.e("WEB", "Handler failed", t)
                Response(500, errorJson("internal error"))
            }
            writeResponse(output, response)
            AppLog.d("WEB", "${request.method} ${request.path} -> ${response.status}")
        }
    }

    private fun readRequest(input: BufferedInputStream): Request {
        val requestLine = readLine(input) ?: throw IOException("empty request")
        val parts = requestLine.split(' ')
        if (parts.size < 2) throw IOException("bad request line")

        val method = parts[0].uppercase()
        val target = parts[1]
        val path = if (target.startsWith("http://") || target.startsWith("https://")) {
            runCatching { URI.create(target).path }.getOrDefault("/")
        } else {
            target.substringBefore('?')
        }.ifBlank { "/" }

        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            if (headers.size >= MAX_HEADERS) throw IOException("too many headers")
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase()] =
                    line.substring(colon + 1).trim()
            }
        }

        val length = headers["content-length"]?.toIntOrNull() ?: 0
        if (length < 0) throw IOException("bad content length")
        if (length > MAX_BODY_BYTES) throw PayloadTooLarge()

        val body = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(body, offset, length - offset)
            if (read < 0) break
            offset += read
        }
        return Request(
            method = method,
            path = path,
            headers = headers,
            body = if (offset == length) body else body.copyOf(offset),
        )
    }

    private fun route(request: Request): Response {
        if (!isAuthorized(request)) {
            return Response(
                status = 401,
                body = errorJson("unauthorized"),
                headers = mapOf("WWW-Authenticate" to "Bearer"),
            )
        }

        val path = request.path.trimEnd('/').ifEmpty { "/" }
        return when {
            request.method == "GET" && path == "/api/health" ->
                Response(200, JSONObject().put("status", "ok").toString())

            request.method == "GET" && path == "/api/downloads" ->
                Response(200, engine.jobs.value.toJsonArray().toString())

            request.method == "POST" && path == "/api/downloads" ->
                addDownload(request)

            else -> {
                val match = JOB_ACTION.matchEntire(path)
                if (match == null) {
                    Response(404, errorJson("not found"))
                } else {
                    val id = runCatching {
                        URLDecoder.decode(match.groupValues[1], StandardCharsets.UTF_8.name())
                    }.getOrElse { match.groupValues[1] }
                    when (match.groupValues[2]) {
                        "start" -> startJob(id)
                        "pause" -> pauseJob(id)
                        "stop" -> stopJob(id)
                        else -> Response(404, errorJson("not found"))
                    }
                }
            }
        }
    }

    private fun addDownload(request: Request): Response {
        val raw = request.body.toString(StandardCharsets.UTF_8)
        val url = runCatching { JSONObject(raw).optString("url", "") }
            .getOrDefault("")
            .trim()
        if (url.isBlank()) return Response(400, errorJson("missing 'url'"))
        return when (val result = engine.enqueue(url)) {
            is EnqueueResult.Queued ->
                Response(201, result.job.toJson().toString())
            EnqueueResult.DuplicateUrl ->
                Response(409, errorJson("URL is already in the download list"))
            EnqueueResult.UnsupportedUrl ->
                Response(400, errorJson("unsupported URL"))
        }
    }

    private fun startJob(id: String): Response {
        val job = engine.jobs.value.firstOrNull { it.id == id }
            ?: return Response(404, errorJson("job not found"))
        if (job.status.isActive) return Response(409, errorJson("job is already running"))
        if (job.status == JobStatus.COMPLETED) {
            return Response(409, errorJson("job is already completed"))
        }
        engine.resume(id)
        val updated = engine.jobs.value.firstOrNull { it.id == id } ?: job
        return Response(200, updated.toJson().toString())
    }

    private fun pauseJob(id: String): Response {
        val job = engine.jobs.value.firstOrNull { it.id == id }
            ?: return Response(404, errorJson("job not found"))
        if (job.status.isFinished) return Response(409, errorJson("job is already finished"))
        if (job.status == JobStatus.STOPPING) return Response(409, errorJson("job is stopping"))
        engine.pause(id)
        val updated = engine.jobs.value.firstOrNull { it.id == id } ?: job
        return Response(202, updated.toJson().toString())
    }

    private fun stopJob(id: String): Response {
        val job = engine.jobs.value.firstOrNull { it.id == id }
            ?: return Response(404, errorJson("job not found"))
        val wasActive = job.status.isActive
        engine.stop(id)
        return if (wasActive) {
            val body = engine.jobs.value.firstOrNull { it.id == id }?.toJson()
                ?: JSONObject().put("id", id).put("status", JobStatus.STOPPING.name)
            Response(202, body.toString())
        } else {
            Response(204, "")
        }
    }

    private fun isAuthorized(request: Request): Boolean {
        val expected = passwordProvider()
        if (expected.isBlank()) return false
        val header = request.headers["authorization"] ?: return false
        val supplied = when {
            header.startsWith("Bearer ", ignoreCase = true) ->
                header.substring(7).trim()

            header.startsWith("Basic ", ignoreCase = true) -> runCatching {
                val decoded = String(
                    Base64.getDecoder().decode(header.substring(6).trim()),
                    StandardCharsets.UTF_8,
                )
                decoded.substringAfter(':', "")
            }.getOrDefault("")

            else -> return false
        }
        return MessageDigest.isEqual(
            supplied.toByteArray(StandardCharsets.UTF_8),
            expected.toByteArray(StandardCharsets.UTF_8),
        )
    }

    private fun writeResponse(output: OutputStream, response: Response) {
        val bytes = response.body.toByteArray(StandardCharsets.UTF_8)
        val builder = StringBuilder()
        builder.append("HTTP/1.1 ${response.status} ${reason(response.status)}\r\n")
        builder.append("Content-Type: application/json; charset=utf-8\r\n")
        builder.append("Content-Length: ${bytes.size}\r\n")
        builder.append("Connection: close\r\n")
        builder.append("Cache-Control: no-store\r\n")
        for ((name, value) in response.headers) {
            builder.append("$name: $value\r\n")
        }
        builder.append("\r\n")
        output.write(builder.toString().toByteArray(StandardCharsets.US_ASCII))
        if (response.status != 204 && bytes.isNotEmpty()) output.write(bytes)
        output.flush()
    }

    private fun readLine(input: InputStream): String? {
        val buffer = ByteArrayOutputStream()
        var byte = input.read()
        if (byte < 0) return null
        while (byte >= 0) {
            if (byte == '\n'.code) break
            if (byte != '\r'.code) {
                if (buffer.size() >= MAX_HEADER_BYTES) throw IOException("line too long")
                buffer.write(byte)
            }
            byte = input.read()
        }
        return buffer.toString(StandardCharsets.UTF_8.name())
    }

    private fun errorJson(message: String): String =
        JSONObject().put("error", message).toString()

    private fun reason(status: Int): String = when (status) {
        200 -> "OK"
        201 -> "Created"
        202 -> "Accepted"
        204 -> "No Content"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        409 -> "Conflict"
        413 -> "Payload Too Large"
        500 -> "Internal Server Error"
        else -> "OK"
    }

    private data class Request(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: ByteArray,
    )

    private data class Response(
        val status: Int,
        val body: String,
        val headers: Map<String, String> = emptyMap(),
    )

    private class PayloadTooLarge : IOException("payload too large")
}
