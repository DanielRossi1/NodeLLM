package nodellm.android

/**
 * Decides whether a paused download resumes when a network returns. Only a download that the network loss paused resumes by
 * itself; a download the user paused, a pause restored after an app restart, or a download without a running node service
 * waits for the user. The HTTP Range resume and the SHA-256 check are unchanged: this only chooses when to call resume.
 */
object DownloadAutoResume {
    fun shouldResume(state: String, pausedByNetwork: Boolean, hasVariant: Boolean, serviceRunning: Boolean, workerAlive: Boolean, online: Boolean): Boolean =
        state == "PAUSED" && pausedByNetwork && hasVariant && serviceRunning && !workerAlive && online
}
