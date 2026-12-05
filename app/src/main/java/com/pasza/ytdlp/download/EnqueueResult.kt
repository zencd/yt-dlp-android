package com.pasza.ytdlp.download

import com.pasza.ytdlp.data.DownloadJob

/** Outcome of asking the engine to add a URL to the queue. */
sealed interface EnqueueResult {
    data class Queued(val job: DownloadJob) : EnqueueResult
    data object UnsupportedUrl : EnqueueResult
    data object DuplicateUrl : EnqueueResult
}
