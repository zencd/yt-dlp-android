package com.pasza.ytdlp.download

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.pasza.ytdlp.R
import com.pasza.ytdlp.data.DownloadJob
import com.pasza.ytdlp.data.JobStatus
import com.pasza.ytdlp.ui.MainActivity
import java.util.Locale

object NotificationHelper {
    const val CHANNEL_ID = "downloads"
    const val NOTIFICATION_ID = 1001
    const val COMPLETED_ID = 1002

    fun createChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Downloads",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Progress of yt-dlp downloads running in the foreground"
            setShowBadge(true)
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(channel)
    }

    fun buildIdle(context: Context): Notification = base(context)
        .setContentTitle("Preparing download…")
        .setContentText("Starting the yt-dlp foreground service")
        .setProgress(0, 0, true)
        .build()

    /** One-shot notification posted after the foreground service goes away. */
    fun notifyCompleted(context: Context, job: DownloadJob) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val notification = base(context)
            .setOngoing(false)
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setContentTitle(job.displayTitle)
            .setContentText("Saved to Downloads/YTDLP")
            .setSubText("yt-dlp")
            .setProgress(0, 0, false)
            .setContentIntent(openAppIntent(context))
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(COMPLETED_ID, notification)
        }
    }

    fun build(context: Context, job: DownloadJob, queuedCount: Int): Notification {
        val pct = job.percent
        val builder = base(context)
            .setContentTitle(job.displayTitle)
            .setContentText(statusLine(job))
            .setSubText(
                if (queuedCount > 0) "yt-dlp • $queuedCount queued" else "yt-dlp"
            )
            .setContentIntent(openAppIntent(context))
            .setNumber(pct)
            .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
            .setProgress(
                100,
                pct,
                job.status == JobStatus.QUEUED || job.status == JobStatus.FETCHING,
            )

        if (job.status == JobStatus.FETCHING || job.status == JobStatus.QUEUED) {
            builder.setProgress(0, 0, true)
        }

        if (job.status == JobStatus.DOWNLOADING || job.status == JobStatus.FETCHING) {
            builder.addAction(
                0,
                "Pause",
                serviceIntent(context, DownloadService.ACTION_PAUSE, job.id, 1),
            )
        }
        if (job.status == JobStatus.QUEUED || job.status == JobStatus.FETCHING ||
            job.status == JobStatus.DOWNLOADING || job.status == JobStatus.PROCESSING
        ) {
            builder.addAction(
                0,
                "Stop",
                serviceIntent(context, DownloadService.ACTION_STOP, job.id, 2),
            )
        }
        return builder.build()
    }

    private fun base(context: Context): NotificationCompat.Builder =
        NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

    private fun statusLine(job: DownloadJob): String {
        val parts = mutableListOf<String>()
        parts += when (job.status) {
            JobStatus.QUEUED -> "Queued"
            JobStatus.FETCHING -> "Fetching info"
            JobStatus.DOWNLOADING -> job.phase.ifBlank { "Downloading" }
            JobStatus.PROCESSING -> job.phase.ifBlank { "Processing" }
            JobStatus.PAUSED -> "Paused"
            JobStatus.STOPPING -> "Stopping"
            JobStatus.COMPLETED -> "Saved to Downloads/YTDLP"
            JobStatus.FAILED -> "Failed"
        }
        if (job.status == JobStatus.DOWNLOADING || job.status == JobStatus.PROCESSING) {
            parts += "${job.percent}%"
            if (job.speedBytesPerSecond > 0) parts += formatSpeed(job.speedBytesPerSecond)
            job.etaSeconds?.let { parts += "ETA ${formatEta(it)}" }
        }
        return parts.joinToString(" • ")
    }

    fun formatEta(seconds: Long): String {
        if (seconds <= 0) return "0s"
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return when {
            h > 0 -> String.format(Locale.US, "%dh %02dm", h, m)
            m > 0 -> String.format(Locale.US, "%dm %02ds", m, s)
            else -> "${s}s"
        }
    }

    fun formatSpeed(bytesPerSecond: Long): String {
        if (bytesPerSecond <= 0) return ""
        val units = arrayOf("B/s", "KiB/s", "MiB/s", "GiB/s")
        var value = bytesPerSecond.toDouble()
        var index = 0
        while (value >= 1024 && index < units.lastIndex) {
            value /= 1024.0
            index++
        }
        return String.format(Locale.US, "%.1f %s", value, units[index])
    }

    private fun openAppIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            10,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun serviceIntent(
        context: Context,
        action: String,
        jobId: String,
        requestCode: Int,
    ): PendingIntent {
        val intent = Intent(context, DownloadService::class.java).apply {
            this.action = action
            putExtra(DownloadService.EXTRA_JOB_ID, jobId)
        }
        return PendingIntent.getService(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
