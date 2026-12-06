package com.pasza.ytdlp.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pasza.ytdlp.data.DownloadJob
import com.pasza.ytdlp.data.JobStatus
import com.pasza.ytdlp.download.DownloadEngine
import com.pasza.ytdlp.download.EnqueueResult
import com.pasza.ytdlp.download.PyBridge
import com.pasza.ytdlp.download.VersionInfo
import com.pasza.ytdlp.download.YtDlpUpdater
import com.pasza.ytdlp.log.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

sealed interface YtDlpUpdateState {
    data object Idle : YtDlpUpdateState
    data object Checking : YtDlpUpdateState
    data class Downloading(val version: String, val percent: Int) : YtDlpUpdateState
    data class Installing(val version: String) : YtDlpUpdateState
    data class UpToDate(val version: String) : YtDlpUpdateState
    data class Updated(val from: String, val to: String) : YtDlpUpdateState
    data class Failed(val message: String) : YtDlpUpdateState
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val engine = DownloadEngine.get(application)
    private val app: Application = application

    val jobs: StateFlow<List<DownloadJob>> = engine.jobs
    val version: StateFlow<VersionInfo?> = engine.version

    private val _updateState = MutableStateFlow<YtDlpUpdateState>(YtDlpUpdateState.Idle)
    val updateState: StateFlow<YtDlpUpdateState> = _updateState.asStateFlow()

    fun addUrls(input: String): List<EnqueueResult> =
        splitUrlInput(input).map { engine.enqueue(it) }
    fun pause(id: String) = engine.pause(id)
    fun resume(id: String) = engine.resume(id)
    fun stop(id: String) = engine.stop(id)
    fun remove(id: String) = engine.remove(id)
    fun clearFinished() = engine.clearFinished()

    fun logFile(): File? = AppLog.file(app)

    fun resetUpdateState() {
        when (_updateState.value) {
            is YtDlpUpdateState.Checking,
            is YtDlpUpdateState.Downloading,
            is YtDlpUpdateState.Installing -> Unit
            else -> _updateState.value = YtDlpUpdateState.Idle
        }
    }

    private sealed interface UpgradeOutcome {
        data class UpToDate(val version: String) : UpgradeOutcome
        data class Updated(val from: String, val to: String) : UpgradeOutcome
        data class Failed(val message: String) : UpgradeOutcome
    }

    fun upgradeYtDlp() {
        when (_updateState.value) {
            is YtDlpUpdateState.Checking,
            is YtDlpUpdateState.Downloading,
            is YtDlpUpdateState.Installing -> return
            else -> Unit
        }
        if (jobs.value.any { it.status.isActive || it.status == JobStatus.QUEUED }) {
            _updateState.value =
                YtDlpUpdateState.Failed("Finish or stop the current download first.")
            return
        }

        viewModelScope.launch {
            _updateState.value = YtDlpUpdateState.Checking
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val current = PyBridge.versionInfo(app)
                        ?: return@runCatching UpgradeOutcome.Failed(
                            "yt-dlp has not loaded yet. Try again in a moment.",
                        )
                    val release = YtDlpUpdater.latestRelease()
                    AppLog.d(
                        "PY",
                        "yt-dlp update check: current=${current.ytDlp} " +
                            "latest=${release.version} requires=${release.requiresPython}",
                    )
                    if (!YtDlpUpdater.supportsPython(release.requiresPython, current.python)) {
                        return@runCatching UpgradeOutcome.Failed(
                            "yt-dlp ${release.version} requires Python " +
                                "${release.requiresPython}, but this app runs " +
                                "Python ${current.python}.",
                        )
                    }
                    if (!YtDlpUpdater.isNewer(release.version, current.ytDlp)) {
                        return@runCatching UpgradeOutcome.UpToDate(current.ytDlp)
                    }

                    _updateState.value =
                        YtDlpUpdateState.Downloading(release.version, 0)
                    val wheel = YtDlpUpdater.downloadWheel(app, release) { percent ->
                        _updateState.value =
                            YtDlpUpdateState.Downloading(release.version, percent)
                    }

                    _updateState.value = YtDlpUpdateState.Installing(release.version)
                    val raw = PyBridge.installYtDlpWheel(app, wheel.absolutePath)
                    wheel.delete()
                    val event = runCatching { JSONObject(raw) }.getOrNull()
                    if (event?.optString("status") == "updated") {
                        UpgradeOutcome.Updated(
                            from = event.optString("from", current.ytDlp),
                            to = event.optString("to", release.version),
                        )
                    } else {
                        UpgradeOutcome.Failed(
                            event?.optString("error")?.takeIf { it.isNotBlank() }
                                ?: "The yt-dlp update failed.",
                        )
                    }
                }
            }

            result.onSuccess { outcome ->
                when (outcome) {
                    is UpgradeOutcome.UpToDate ->
                        _updateState.value = YtDlpUpdateState.UpToDate(outcome.version)
                    is UpgradeOutcome.Updated -> {
                        engine.refreshVersion()
                        _updateState.value =
                            YtDlpUpdateState.Updated(outcome.from, outcome.to)
                    }
                    is UpgradeOutcome.Failed ->
                        _updateState.value = YtDlpUpdateState.Failed(outcome.message)
                }
            }.onFailure { t ->
                AppLog.e("PY", "yt-dlp update failed", t)
                _updateState.value = YtDlpUpdateState.Failed(
                    t.message ?: t.javaClass.simpleName,
                )
            }
        }
    }
}
