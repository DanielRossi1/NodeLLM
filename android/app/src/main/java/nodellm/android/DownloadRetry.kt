package nodellm.android

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** A non-2xx answer from Hugging Face or its CDN; the status decides whether a new attempt can help. */
class HubStatusException(val status: Int) : IllegalStateException(HubHttp.diagnostic(status))

enum class RetryKind { TRANSIENT, EXPIRED_LINK }

/**
 * Backoff for transfer attempts that fail without progress. A failure that moved the file forward starts the count again.
 * A 403 or 410 usually means a signed CDN link expired: each attempt resolves the Hub URL again, so two renewals are enough.
 */
class DownloadRetry(val maxAttempts: Int = 8, val baseDelayMillis: Long = 2_000, val maxDelayMillis: Long = 60_000) {
    /** [failures] is the number of consecutive failed attempts so far, starting at 1. */
    fun delayMillis(failures: Int): Long = (baseDelayMillis shl (failures - 1).coerceIn(0, 20)).coerceAtMost(maxDelayMillis)
    fun limitFor(kind: RetryKind): Int = if (kind == RetryKind.EXPIRED_LINK) minOf(2, maxAttempts) else maxAttempts

    companion object {
        /** Null when another attempt cannot help: rejected requests, unavailable repositories, full disk, refused egress, bad data. */
        fun classify(error: Exception): RetryKind? = when {
            error is HubStatusException -> when (error.status) {
                403, 410 -> RetryKind.EXPIRED_LINK
                408, 429, in 500..599 -> RetryKind.TRANSIENT
                else -> null
            }
            error is IOException && !storageFull(error) -> RetryKind.TRANSIENT
            else -> null
        }

        fun storageFull(error: IOException): Boolean = error.message?.let { "ENOSPC" in it || "No space left" in it } == true

        /** The real cause, in English, shown while a retry is pending and when retries are exhausted. */
        fun cause(error: Exception): String = when (error) {
            is HubStatusException ->
                if (error.status in setOf(403, 410)) "The download link expired (HTTP ${error.status})" else "Hugging Face answered HTTP ${error.status}"
            is SocketTimeoutException -> "Connection timed out"
            is UnknownHostException -> "No network route to Hugging Face"
            is IOException -> "Connection lost"
            else -> error.message?.take(120) ?: "Download error"
        }
    }
}
