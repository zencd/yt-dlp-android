package com.pasza.ytdlp

import android.app.Application
import android.os.Build
import com.pasza.ytdlp.download.DownloadEngine
import com.pasza.ytdlp.download.NotificationHelper
import com.pasza.ytdlp.log.AppLog

class YtDlpApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)

        val prefs = getSharedPreferences("app_state", MODE_PRIVATE)
        val firstStart = !prefs.getBoolean("first_start_done", false)
        if (firstStart) {
            AppLog.d(
                "APP",
                "First start: ${Build.MANUFACTURER} ${Build.MODEL}, " +
                    "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), " +
                    "ABIs=${Build.SUPPORTED_ABIS.joinToString()}",
            )
        }

        NotificationHelper.createChannel(this)
        AppLog.d("APP", "Log file: ${AppLog.path(this)}")

        // This also warms up Python and records the actual loaded yt-dlp version.
        DownloadEngine.get(this)

        if (firstStart) {
            prefs.edit().putBoolean("first_start_done", true).apply()
        }
    }
}
