package com.pasza.ytdlp.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.pasza.ytdlp.data.DownloadJob
import com.pasza.ytdlp.download.DownloadEngine
import com.pasza.ytdlp.download.VersionInfo
import com.pasza.ytdlp.log.AppLog
import kotlinx.coroutines.flow.StateFlow
import java.io.File

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val engine = DownloadEngine.get(application)

    val jobs: StateFlow<List<DownloadJob>> = engine.jobs
    val version: StateFlow<VersionInfo?> = engine.version

    fun addUrl(url: String) = engine.enqueue(url)
    fun pause(id: String) = engine.pause(id)
    fun resume(id: String) = engine.resume(id)
    fun stop(id: String) = engine.stop(id)
    fun remove(id: String) = engine.remove(id)
    fun clearFinished() = engine.clearFinished()

    fun logFile(): File? = AppLog.file(getApplication())
}
