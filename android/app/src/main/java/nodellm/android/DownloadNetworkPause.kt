package nodellm.android

/**
 * Raised when the phone is offline during a transfer. It is a pause, not a failure: the partial file is kept and the
 * download waits (state PAUSED). When a network returns it resumes by itself (see [DownloadAutoResume]) with an HTTP Range
 * request from the saved size; a user pause never resumes by itself.
 */
class DownloadNetworkPause(val received: Long) : IllegalStateException("Paused: waiting for a network connection") {
    companion object {
        const val NOTICE_AUTO_RESUME = "Paused: no network. It resumes when the connection is back."
        const val NOTICE_MANUAL_RESUME = "Paused: no network. Tap Resume when the connection is back."
        /** The notice matches what happens next: auto-resume only while the node service runs (see [DownloadAutoResume]). */
        fun notice(autoResumeArmed: Boolean): String = if (autoResumeArmed) NOTICE_AUTO_RESUME else NOTICE_MANUAL_RESUME
    }
}
