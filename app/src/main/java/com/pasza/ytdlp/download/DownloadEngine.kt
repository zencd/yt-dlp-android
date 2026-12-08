package com.pasza.ytdlp.download

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.pasza.ytdlp.data.DownloadJob
import com.pasza.ytdlp.data.JobStatus
import com.pasza.ytdlp.data.JobStore
import com.pasza.ytdlp.log.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Owns the (single) download queue.  Only one yt-dlp job runs at a time; all
 * other jobs wait in QUEUED.  State is kept in memory and mirrored to
 * SharedPreferences so a process restart never silently loses the queue.
 */
class DownloadEngine private constructor(private val app: Application) {

    enum class CancelIntent { PAUSE, STOP }

    companion object {
        @Volatile
        private var instance: DownloadEngine? = null

        fun get(context: Context): DownloadEngine =
            instance ?: synchronized(this) {
                instance ?: DownloadEngine(context.applicationContext as Application).also {
                    instance = it
                }
            }
    }

    private val store = JobStore(app)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val workerLock = Any()
    private val enqueueLock = Any()

    private val _jobs = MutableStateFlow<List<DownloadJob>>(emptyList())
    val jobs: StateFlow<List<DownloadJob>> = _jobs.asStateFlow()

    private val _version = MutableStateFlow<VersionInfo?>(null)
    val version: StateFlow<VersionInfo?> = _version.asStateFlow()

    private val cancelFlag = AtomicBoolean(false)
    private val cancelIntent = AtomicReference<CancelIntent?>(null)

    @Volatile
    private var activeId: String? = null

    @Volatile
    private var worker: kotlinx.coroutines.Job? = null

    @Volatile
    private var lastProgressPersist = 0L

    @Volatile
    private var lastPersistedTitle = ""

    private val workRoot: File by lazy {
        val external = app.getExternalFilesDir("work")
        external ?: File(app.filesDir, "work")
    }

    init {
        _jobs.value = store.load()
        AppLog.d("ENGINE", "Loaded ${_jobs.value.size} job(s) from storage")
        _jobs.value.firstOrNull { it.title.isNotBlank() }?.let { lastPersistedTitle = it.title }

        scope.launch {
            val info = PyBridge.versionInfo(app)
            if (info != null) {
                _version.value = info
                AppLog.d(
                    "APP",
                    "yt-dlp version: ${info.ytDlp} (Python ${info.python}, ${info.implementation})",
                )
            }
        }

        // Continue anything that was queued before the process was recreated.
        scope.launch {
            if (_jobs.value.any { it.status == JobStatus.QUEUED }) {
                ensureService()
                pump()
            }
        }
    }

    fun enqueue(url: String): EnqueueResult {
        val clean = url.trim()
        if (!isSupportedUrl(clean)) {
            AppLog.e("ENGINE", "Rejected unsupported URL: $clean")
            return EnqueueResult.UnsupportedUrl
        }
        val job = synchronized(enqueueLock) {
            if (_jobs.value.any { it.url == clean }) {
                AppLog.d("ENGINE", "Skipped duplicate URL: $clean")
                return EnqueueResult.DuplicateUrl
            }
            DownloadJob(id = UUID.randomUUID().toString(), url = clean).also { created ->
                _jobs.update { it + created }
            }
        }
        persist()
        AppLog.d("ENGINE", "Queued ${job.id}: $clean")
        ensureService()
        pump()
        return EnqueueResult.Queued(job)
    }

    fun pause(id: String) {
        val job = find(id) ?: return
        when {
            job.id == activeId && job.status.isActive -> {
                AppLog.d("ENGINE", "Pause requested for $id")
                cancelIntent.set(CancelIntent.PAUSE)
                cancelFlag.set(true)
                mutate(id) { it.copy(message = "Pausing…", phase = "Pausing") }
            }
            job.status == JobStatus.QUEUED -> {
                mutate(id) {
                    it.copy(
                        status = JobStatus.PAUSED,
                        phase = "Paused",
                        message = "Tap Resume to start.",
                    )
                }
                persist()
            }
            job.status == JobStatus.PAUSED -> Unit
        }
    }

    fun resume(id: String) {
        val job = find(id) ?: return
        if (job.status.isActive || job.status == JobStatus.COMPLETED) return
        mutate(id) {
            it.copy(
                status = JobStatus.QUEUED,
                phase = "Queued",
                message = "",
                error = null,
                etaSeconds = null,
                speedBytesPerSecond = 0L,
                autoRetried = false,
            )
        }
        persist()
        AppLog.d("ENGINE", "Resume requested for $id")
        ensureService()
        pump()
    }

    fun stop(id: String) {
        val job = find(id) ?: return
        when {
            job.id == activeId && job.status.isActive -> {
                AppLog.d("ENGINE", "Stop requested for $id")
                cancelIntent.set(CancelIntent.STOP)
                cancelFlag.set(true)
                mutate(id) {
                    it.copy(
                        status = JobStatus.STOPPING,
                        phase = "Stopping",
                        message = "Stopping download…",
                        speedBytesPerSecond = 0L,
                        etaSeconds = null,
                    )
                }
                persist()
            }
            else -> {
                removeJob(id)
            }
        }
    }

    fun remove(id: String) {
        val job = find(id) ?: return
        if (job.id == activeId && job.status.isActive) {
            stop(id)
            return
        }
        removeJob(id)
    }

    /** Re-read the version after a runtime yt-dlp update. */
    fun refreshVersion() {
        scope.launch {
            PyBridge.invalidateVersionCache()
            val info = PyBridge.versionInfo(app) ?: return@launch
            _version.value = info
            AppLog.d(
                "APP",
                "yt-dlp version: ${info.ytDlp} (${info.source}, Python ${info.python})",
            )
        }
    }

    fun hasWork(): Boolean = _jobs.value.any {
        it.status == JobStatus.QUEUED || it.status.isActive
    }

    fun activeOrNext(): DownloadJob? =
        _jobs.value.firstOrNull { it.status.isRunning || it.status == JobStatus.STOPPING }
            ?: _jobs.value.firstOrNull { it.status == JobStatus.QUEUED }

    fun clearFinished() {
        val changed = _jobs.value.any { it.status.isFinished }
        if (!changed) return
        _jobs.update { list -> list.filter { !it.status.isFinished } }
        persist()
    }

    /** Called if Android imposes a foreground-service timeout. */
    fun stopActiveForTimeout() {
        activeId?.let { pause(it) }
    }

    private fun pump() {
        synchronized(workerLock) {
            if (worker?.isActive == true) return
            val next = _jobs.value.firstOrNull { it.status == JobStatus.QUEUED } ?: return
            ensureService()
            AppLog.d("ENGINE", "Starting worker for ${next.id}")
            worker = scope.launch { runJob(next.id) }
        }
    }

    private fun runJob(jobId: String) {
        activeId = jobId
        cancelFlag.set(false)
        cancelIntent.set(null)
        lastProgressPersist = 0L

        val job = find(jobId) ?: run {
            finishWorker(jobId)
            return
        }

        val networkMode = DownloadNetworkSettings.mode(app)
        val network = DownloadNetworkBinder.select(app, networkMode)
        if (networkMode != DownloadNetworkMode.ANY_PREFER_WIFI && network == null) {
            val label = if (networkMode == DownloadNetworkMode.WIFI_ONLY) "Wi-Fi" else "cellular"
            AppLog.d("ENGINE", "Download blocked: no $label network available")
            failJob(jobId, "No $label network available. Change the download network in Settings.")
            finishWorker(jobId)
            return
        }
        DownloadNetworkBinder.activate(network)
        AppLog.d("ENGINE", "Download network: ${networkMode.key}")

        val dest = workDir(jobId)
        dest.mkdirs()

        AppLog.d("ENGINE", "Job $jobId started: ${job.url}")
        AppLog.d("ENGINE", "Job directory: ${dest.absolutePath}")
        mutate(jobId) {
            it.copy(
                status = JobStatus.FETCHING,
                phase = "Fetching video info",
                progress = 0f,
                downloadedBytes = 0L,
                totalBytes = 0L,
                speedBytesPerSecond = 0L,
                etaSeconds = null,
                message = "",
                error = null,
            )
        }
        persist()

        val raw = try {
            PyBridge.download(
                context = app,
                url = job.url,
                destDir = dest.absolutePath,
                logPath = AppLog.path(app),
                control = PyControl(cancelFlag),
                progress = PyProgress { payload -> handleProgress(jobId, payload) },
                existing = PyExistingFile(app),
            )
        } catch (t: Throwable) {
            AppLog.e("ENGINE", "Python bridge failed for $jobId", t)
            if (cancelFlag.get()) {
                handleCancelled(jobId)
                finishWorker(jobId)
                return
            }
            failJob(jobId, "yt-dlp crashed: ${t.message ?: t.javaClass.simpleName}")
            finishWorker(jobId)
            return
        }

        val result = WorkerResult.parse(raw)
        when (result.status) {
            "completed" -> completeJob(jobId, result)
            "exists" -> completeExistingJob(jobId, result)
            "cancelled" -> handleCancelled(jobId)
            else -> failJob(jobId, result.error ?: "Unknown yt-dlp error")
        }
        finishWorker(jobId)
    }

    /**
     * The target file was already in Downloads, so yt-dlp was not asked to
     * download it.  Mark the job as completed and point at the existing file.
     */
    private fun completeExistingJob(jobId: String, result: WorkerResult) {
        if (result.outputName == null) {
            failJob(jobId, "Found an existing file but its details were missing")
            return
        }
        result.title?.takeIf { it.isNotBlank() }?.let { title ->
            mutate(jobId) { it.copy(title = title) }
        }
        val size = result.size.coerceAtLeast(0L)
        mutate(jobId) {
            it.copy(
                status = JobStatus.COMPLETED,
                phase = "Already downloaded",
                progress = 100f,
                message = "File already exists; download skipped.",
                error = null,
                outputName = result.outputName,
                outputPath = result.outputPath,
                outputUri = result.outputUri,
                downloadedBytes = size,
                totalBytes = size,
                speedBytesPerSecond = 0L,
                etaSeconds = null,
            )
        }
        persist()
        find(jobId)?.let { NotificationHelper.notifyCompleted(app, it) }
        AppLog.d(
            "ENGINE",
            "Job $jobId skipped; file already exists: ${result.outputPath}",
        )
        runCatching { workDir(jobId).deleteRecursively() }
    }

    private fun completeJob(jobId: String, result: WorkerResult) {
        val file = result.filePath?.let { File(it) }
        if (file == null || !file.exists()) {
            failJob(jobId, "yt-dlp finished but did not produce a file")
            return
        }
        result.title?.takeIf { it.isNotBlank() }?.let { title ->
            mutate(jobId) { it.copy(title = title) }
        }
        mutate(jobId) {
            it.copy(
                status = JobStatus.PROCESSING,
                phase = "Saving to Downloads",
                progress = 0f,
                speedBytesPerSecond = 0L,
                etaSeconds = null,
                message = "",
            )
        }
        persist()

        try {
            val published = FilePublisher.publish(app, file) { fraction ->
                mutate(jobId) {
                    it.copy(
                        phase = "Saving to Downloads",
                        progress = (fraction * 100f).coerceIn(0f, 100f),
                    )
                }
            }
            mutate(jobId) {
                it.copy(
                    status = JobStatus.COMPLETED,
                    phase = "Saved",
                    progress = 100f,
                    message = "",
                    error = null,
                    outputName = published.displayName,
                    outputPath = published.relativePath + published.displayName,
                    outputUri = published.uri.toString(),
                    downloadedBytes = file.length(),
                    totalBytes = file.length(),
                )
            }
            persist()
            find(jobId)?.let { NotificationHelper.notifyCompleted(app, it) }
            AppLog.d(
                "ENGINE",
                "Job $jobId completed -> ${published.relativePath}${published.displayName}",
            )
            runCatching { file.delete() }
            runCatching { workDir(jobId).deleteRecursively() }
        } catch (t: Throwable) {
            AppLog.e("ENGINE", "Saving job $jobId to Downloads failed", t)
            failJob(jobId, "Downloaded, but saving to Downloads failed: ${t.message}")
        }
    }

    private fun handleCancelled(jobId: String) {
        val intent = cancelIntent.get()
        val job = find(jobId)
        if (job == null) {
            runCatching { workDir(jobId).deleteRecursively() }
            return
        }
        when (intent) {
            CancelIntent.STOP -> {
                AppLog.d("ENGINE", "Job $jobId stopped by user; deleting partial data")
                runCatching { workDir(jobId).deleteRecursively() }
                _jobs.update { list -> list.filterNot { it.id == jobId } }
                persist()
            }
            CancelIntent.PAUSE, null -> {
                AppLog.d("ENGINE", "Job $jobId paused; partial data kept for resume")
                mutate(jobId) {
                    it.copy(
                        status = JobStatus.PAUSED,
                        phase = "Paused",
                        message = "Tap Resume to continue where it left off.",
                        speedBytesPerSecond = 0L,
                        etaSeconds = null,
                    )
                }
                persist()
            }
        }
    }

    private fun failJob(jobId: String, error: String) {
        AppLog.e("ENGINE", "Job $jobId failed: $error")
        mutate(jobId) {
            it.copy(
                status = JobStatus.FAILED,
                phase = "Failed",
                error = error,
                message = error,
                speedBytesPerSecond = 0L,
                etaSeconds = null,
            )
        }
        persist()
    }

    private fun finishWorker(jobId: String) {
        DownloadNetworkBinder.activate(null)
        synchronized(workerLock) {
            if (activeId == jobId) activeId = null
            worker = null
        }
        if (_jobs.value.any { it.status == JobStatus.QUEUED }) {
            pump()
        } else if (cancelIntent.get() == null) {
            retryFailedJobs()
        }
    }

    /**
     * Called once the queue is empty.  Every failed job gets one automatic
     * retry so a transient network problem does not require manual action.
     * Manual "Retry" resets the flag, allowing a fresh automatic retry later.
     */
    private fun retryFailedJobs() {
        val retryable = _jobs.value.filter {
            it.status == JobStatus.FAILED && !it.autoRetried
        }
        if (retryable.isEmpty()) return
        val ids = retryable.mapTo(HashSet()) { it.id }
        _jobs.update { list ->
            list.map { job ->
                if (job.id in ids) {
                    job.copy(
                        status = JobStatus.QUEUED,
                        phase = "Queued",
                        progress = 0f,
                        downloadedBytes = 0L,
                        totalBytes = 0L,
                        speedBytesPerSecond = 0L,
                        etaSeconds = null,
                        message = "Retrying after failure",
                        error = null,
                        autoRetried = true,
                    )
                } else {
                    job
                }
            }
        }
        persist()
        AppLog.d("ENGINE", "Queue finished; retrying ${ids.size} failed job(s)")
        ensureService()
        pump()
    }

    private fun handleProgress(jobId: String, payload: String) {
        val job = find(jobId) ?: return
        if (job.status == JobStatus.STOPPING) return
        val o = try {
            JSONObject(payload)
        } catch (t: Throwable) {
            return
        }
        when (o.optString("status")) {
            "preparing" -> {
                val title = o.optString("title", "")
                val total = o.optLong("total", 0L)
                mutate(jobId) {
                    it.copy(
                        title = title.ifBlank { it.title },
                        phase = "Fetching video info",
                        totalBytes = if (total > 0) total else it.totalBytes,
                        message = "",
                    )
                }
            }
            "downloading" -> {
                val total = o.optLong("total", 0L)
                val downloaded = o.optLong("downloaded", 0L)
                val pct = if (total > 0) {
                    (downloaded.toDouble() / total.toDouble() * 100.0).coerceIn(0.0, 100.0)
                } else {
                    o.optDouble("percent", 0.0).coerceIn(0.0, 100.0)
                }.toFloat()
                val title = o.optString("title", "")
                val phase = o.optString("phase", "Downloading")
                val speed = o.optDouble("speed", 0.0).toLong()
                val eta = if (o.has("eta") && !o.isNull("eta")) o.optLong("eta") else null
                mutate(jobId) {
                    it.copy(
                        title = title.ifBlank { it.title },
                        status = if (it.status == JobStatus.FETCHING || it.status == JobStatus.QUEUED) {
                            JobStatus.DOWNLOADING
                        } else {
                            it.status
                        },
                        phase = phase,
                        progress = pct,
                        downloadedBytes = downloaded,
                        totalBytes = total,
                        speedBytesPerSecond = speed,
                        etaSeconds = eta,
                        message = "",
                    )
                }
                maybePersistProgress(title)
            }
            "finished" -> {
                val title = o.optString("title", "")
                val pct = o.optDouble("percent", 100.0).toFloat().coerceIn(0f, 100f)
                mutate(jobId) {
                    it.copy(
                        title = title.ifBlank { it.title },
                        status = JobStatus.PROCESSING,
                        phase = "Processing",
                        progress = pct,
                        speedBytesPerSecond = 0L,
                        etaSeconds = null,
                    )
                }
                persist()
            }
            "postprocessing" -> {
                val title = o.optString("title", "")
                val phase = o.optString("phase", "Processing")
                mutate(jobId) {
                    it.copy(
                        title = title.ifBlank { it.title },
                        status = JobStatus.PROCESSING,
                        phase = phase,
                        speedBytesPerSecond = 0L,
                        etaSeconds = null,
                    )
                }
            }
            "error" -> {
                mutate(jobId) { it.copy(phase = "Error", speedBytesPerSecond = 0L, etaSeconds = null) }
            }
        }
    }

    private fun maybePersistProgress(title: String) {
        val now = System.currentTimeMillis()
        if (now - lastProgressPersist > 4000 || title != lastPersistedTitle) {
            lastProgressPersist = now
            lastPersistedTitle = title
            persist()
        }
    }

    private fun removeJob(id: String) {
        AppLog.d("ENGINE", "Removing job $id")
        _jobs.update { list -> list.filterNot { it.id == id } }
        persist()
        scope.launch {
            runCatching { workDir(id).deleteRecursively() }
        }
    }

    private fun mutate(id: String, block: (DownloadJob) -> DownloadJob) {
        _jobs.update { list ->
            list.map { if (it.id == id) block(it) else it }
        }
    }

    private fun find(id: String): DownloadJob? = _jobs.value.firstOrNull { it.id == id }

    private fun persist() {
        store.save(_jobs.value)
    }

    fun workDir(jobId: String): File = File(workRoot, jobId)

    private fun ensureService() {
        try {
            val intent = Intent(app, DownloadService::class.java)
            ContextCompat.startForegroundService(app, intent)
        } catch (t: Throwable) {
            AppLog.e("ENGINE", "Could not start download service", t)
        }
    }

    private fun isSupportedUrl(url: String): Boolean {
        if (url.isBlank()) return false
        val lower = url.lowercase()
        return lower.startsWith("http://") || lower.startsWith("https://")
    }

    fun onServiceDestroyed() {
        // The worker keeps running if the process is still alive; the service is
        // restarted on the next queued/active job.
    }
}
