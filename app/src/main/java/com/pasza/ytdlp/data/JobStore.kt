package com.pasza.ytdlp.data

import android.content.Context
import com.pasza.ytdlp.log.AppLog
import org.json.JSONArray

class JobStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("download_jobs", Context.MODE_PRIVATE)

    fun load(): List<DownloadJob> {
        val raw = prefs.getString(KEY_JOBS, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    runCatching { DownloadJob.fromJson(array.getJSONObject(i)) }
                        .onSuccess { job ->
                            // Anything that was mid-flight when the process died is
                            // left resumable instead of silently disappearing.
                            if (job.status.isActive || job.status == JobStatus.STOPPING) {
                                add(
                                    job.copy(
                                        status = JobStatus.PAUSED,
                                        phase = "Paused",
                                        message = "Interrupted while the app was in the background. Tap Resume.",
                                        speedBytesPerSecond = 0L,
                                        etaSeconds = null,
                                    )
                                )
                            } else {
                                add(job)
                            }
                        }
                }
            }
        } catch (t: Throwable) {
            AppLog.e("STORE", "Could not read saved jobs", t)
            emptyList()
        }
    }

    fun save(jobs: List<DownloadJob>) {
        try {
            prefs.edit().putString(KEY_JOBS, jobs.toJsonArray().toString()).apply()
        } catch (t: Throwable) {
            AppLog.e("STORE", "Could not save jobs", t)
        }
    }

    private companion object {
        const val KEY_JOBS = "jobs"
    }
}
