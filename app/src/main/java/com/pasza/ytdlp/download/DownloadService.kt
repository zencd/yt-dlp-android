package com.pasza.ytdlp.download

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.pasza.ytdlp.data.JobStatus
import com.pasza.ytdlp.log.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Foreground service whose only job is to keep the process (and therefore the
 * embedded CPython/yt-dlp worker) alive and to host the progress notification.
 */
class DownloadService : Service() {

    companion object {
        const val ACTION_PAUSE = "com.pasza.ytdlp.action.PAUSE"
        const val ACTION_RESUME = "com.pasza.ytdlp.action.RESUME"
        const val ACTION_STOP = "com.pasza.ytdlp.action.STOP"
        const val EXTRA_JOB_ID = "com.pasza.ytdlp.extra.JOB_ID"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var engine: DownloadEngine
    private lateinit var wakeLock: PowerManager.WakeLock
    private var wifiLock: WifiManager.WifiLock? = null
    private var foregroundStarted = false
    private var shuttingDown = false

    override fun onCreate() {
        super.onCreate()
        engine = DownloadEngine.get(this)
        NotificationHelper.createChannel(this)
        startForegroundCompat(NotificationHelper.buildIdle(this))

        val powerManager = getSystemService(PowerManager::class.java)
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "ytdlp:download",
        ).apply { setReferenceCounted(false) }

        val wifiManager = applicationContext.getSystemService(WifiManager::class.java)
        if (wifiManager != null) {
            wifiLock = runCatching {
                wifiManager.createWifiLock(
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF,
                    "ytdlp:wifi",
                ).apply { setReferenceCounted(false) }
            }.getOrNull()
        }

        if (!NotificationManagerCompat.from(this).areNotificationsEnabled()) {
            AppLog.d("SERVICE", "Notifications are disabled by the user")
        }

        scope.launch {
            engine.jobs.collectLatest { jobs ->
                if (!engine.hasWork()) {
                    // Small grace period so a finishing job can hand over.
                    delay(400)
                    if (!engine.hasWork()) {
                        shutdown()
                        return@collectLatest
                    }
                }
                val job = engine.activeOrNext()
                if (job != null) {
                    acquireLocks()
                    val queued = jobs.count { it.status == JobStatus.QUEUED }
                    val canNotify = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                        ContextCompat.checkSelfPermission(
                            this@DownloadService,
                            Manifest.permission.POST_NOTIFICATIONS,
                        ) == PackageManager.PERMISSION_GRANTED
                    if (canNotify) {
                        try {
                            NotificationManagerCompat.from(this@DownloadService).notify(
                                NotificationHelper.NOTIFICATION_ID,
                                NotificationHelper.build(this@DownloadService, job, queued),
                            )
                        } catch (t: Throwable) {
                            AppLog.e("SERVICE", "Could not update notification", t)
                        }
                    }
                    delay(300)
                }
            }
        }
        AppLog.d("SERVICE", "Foreground service created")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> intent.getStringExtra(EXTRA_JOB_ID)?.let { engine.pause(it) }
            ACTION_RESUME -> intent.getStringExtra(EXTRA_JOB_ID)?.let { engine.resume(it) }
            ACTION_STOP -> intent.getStringExtra(EXTRA_JOB_ID)?.let { engine.stop(it) }
            else -> Unit
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTimeout(startId: Int) {
        if (Build.VERSION.SDK_INT >= 35) {
            AppLog.e("SERVICE", "Foreground service timeout; pausing queue")
            engine.stopActiveForTimeout()
            shutdown()
        }
    }

    override fun onDestroy() {
        AppLog.d("SERVICE", "Foreground service destroyed")
        scope.cancel()
        releaseLocks()
        if (foregroundStarted) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
        }
        engine.onServiceDestroyed()
        super.onDestroy()
    }

    private fun shutdown() {
        if (shuttingDown) return
        shuttingDown = true
        AppLog.d("SERVICE", "No more work; stopping foreground service")
        releaseLocks()
        if (foregroundStarted) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
        }
        stopSelf()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NotificationHelper.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NotificationHelper.NOTIFICATION_ID, notification)
        }
        foregroundStarted = true
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireLocks() {
        if (::wakeLock.isInitialized && !wakeLock.isHeld) {
            wakeLock.acquire()
            AppLog.d("SERVICE", "Partial wake lock acquired")
        }
        wifiLock?.let {
            if (!it.isHeld) {
                runCatching {
                    it.acquire()
                    AppLog.d("SERVICE", "Wifi high-performance lock acquired")
                }
            }
        }
    }

    private fun releaseLocks() {
        if (::wakeLock.isInitialized && wakeLock.isHeld) {
            wakeLock.release()
            AppLog.d("SERVICE", "Partial wake lock released")
        }
        wifiLock?.let {
            if (it.isHeld) {
                runCatching { it.release() }
            }
        }
    }
}
