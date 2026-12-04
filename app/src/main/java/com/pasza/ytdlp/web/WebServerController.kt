package com.pasza.ytdlp.web

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.pasza.ytdlp.download.DownloadEngine
import com.pasza.ytdlp.log.AppLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

sealed interface WebServerState {
    data object Stopped : WebServerState
    data object Starting : WebServerState
    data object Stopping : WebServerState
    data class Running(val url: String) : WebServerState
    data class Error(val message: String) : WebServerState
}

/** Owns the local REST server and keeps its UI state in sync with the service. */
object WebServerController {
    const val PORT = 8765

    private val _state = MutableStateFlow<WebServerState>(WebServerState.Stopped)
    val state: StateFlow<WebServerState> = _state.asStateFlow()

    @Volatile
    private var server: WebServer? = null

    @Volatile
    private var stopRequested = false

    fun start(context: Context) {
        when (_state.value) {
            is WebServerState.Running,
            WebServerState.Starting,
            WebServerState.Stopping -> return
            else -> Unit
        }
        stopRequested = false
        _state.value = WebServerState.Starting
        try {
            val intent = Intent(context, WebServerService::class.java)
                .setAction(WebServerService.ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        } catch (t: Throwable) {
            AppLog.e("WEB", "Could not start web server service", t)
            _state.value = WebServerState.Error(t.message ?: t.javaClass.simpleName)
        }
    }

    fun stop(context: Context) {
        stopRequested = true
        _state.value = WebServerState.Stopping
        val stopped = context.stopService(Intent(context, WebServerService::class.java))
        if (!stopped) _state.value = WebServerState.Stopped
    }

    /** Called by [WebServerService] once it is in the foreground. */
    fun startServer(context: Context): Result<String> {
        if (stopRequested) {
            return Result.failure(IllegalStateException("server start was cancelled"))
        }
        server?.let { return Result.success(runningUrl() ?: localUrl()) }

        return runCatching {
            val instance = WebServer(
                port = PORT,
                engine = DownloadEngine.get(context),
                passwordProvider = { WebServerSettings.password(context) },
            )
            instance.start()
            server = instance
            val url = localUrl()
            _state.value = WebServerState.Running(url)
            AppLog.d("WEB", "Web server listening on $url")
            url
        }.onFailure { t ->
            server = null
            _state.value = WebServerState.Error(t.message ?: t.javaClass.simpleName)
            AppLog.e("WEB", "Web server failed to start", t)
        }
    }

    fun stopServer() {
        server?.let {
            runCatching { it.stop() }
            server = null
            AppLog.d("WEB", "Web server stopped")
        }
        if (_state.value is WebServerState.Running ||
            _state.value is WebServerState.Starting ||
            _state.value is WebServerState.Stopping
        ) {
            _state.value = WebServerState.Stopped
        }
    }

    fun runningUrl(): String? = (_state.value as? WebServerState.Running)?.url

    fun localUrl(): String {
        val ip = localIpv4Addresses().firstOrNull()
        return if (ip != null) "http://$ip:$PORT" else "http://<device-ip>:$PORT"
    }

    fun localIpv4Addresses(): List<String> = runCatching {
        Collections.list(NetworkInterface.getNetworkInterfaces())
            .asSequence()
            .filter { it.isUp && !it.isLoopback }
            .sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
            .flatMap { Collections.list(it.inetAddresses).asSequence() }
            .filterIsInstance<Inet4Address>()
            .filter { it.isSiteLocalAddress }
            .mapNotNull { it.hostAddress }
            .distinct()
            .toList()
    }.getOrDefault(emptyList())
}
