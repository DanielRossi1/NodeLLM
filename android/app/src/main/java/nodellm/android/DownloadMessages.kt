package nodellm.android

import java.io.IOException

/** User-facing download failures. Free storage is measured again after a write error, so a full disk is not reported as a network problem. */
object DownloadMessages {
    /** Kept free beyond the remaining bytes, as the start check has always required. */
    const val MARGIN = 64L * 1024 * 1024
    fun storageShort(remaining: Long, usable: Long) = remaining + MARGIN > usable
    fun notEnoughStorage(remaining: Long, usable: Long) =
        "Not enough free storage on the phone: free ${mib(remaining + MARGIN - usable)} MiB and try again."
    /** [failedAttempts] is the consecutive failed attempts before giving up; the cause names what each attempt hit. */
    fun failure(error: Exception, remaining: Long, usable: Long?, failedAttempts: Int = 0): String? = when {
        error is IOException && usable != null && storageShort(remaining, usable) -> notEnoughStorage(remaining, usable)
        error is IOException && DownloadRetry.storageFull(error) -> "Not enough free storage on the phone: free space and try again."
        error is IOException -> "The download was interrupted (${DownloadRetry.cause(error)})" +
            (if (failedAttempts > 1) " after $failedAttempts attempts" else "") + ". Check the network and resume."
        else -> error.message?.takeIf { it.isNotBlank() }?.take(200) ?: "The download stopped unexpectedly (${error::class.java.simpleName}). Resume to continue from the saved bytes."
    }
    /** An import has no size known in advance: a write error with almost no free space left is reported as storage, not as the raw I/O text. */
    fun importFailure(error: Exception, usable: Long?): Exception =
        if (error is IOException && usable != null && usable < MARGIN) IllegalStateException("Not enough free storage on the phone to import this model: free space and try again.", error) else error
    private fun mib(bytes: Long) = (bytes.coerceAtLeast(1) + (1L shl 20) - 1) shr 20
}
