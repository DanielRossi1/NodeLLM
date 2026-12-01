package nodellm.gateway

/** How long a tool call waits for the master's answer. Measured from the call itself, never from a poll, and long enough for a
 *  person reading a card on a phone. A call that never started says so in the words the model reads, so it cannot claim the work was done. */
internal object ToolApprovalWindow {
    const val DEFAULT_MILLIS = 15 * 60_000L
    private const val MINIMUM_MILLIS = 60_000L
    private const val MAXIMUM_MILLIS = 60 * 60_000L
    const val DENIED = "denied"
    /** Start of the text the model reads after a denial; a repeat of the same call is answered with that text, never resubmitted. */
    const val DENIED_PREFIX = "The user denied "
    const val EXPIRED = "expired"
    const val REVOKED = "revoked"
    private val NOT_STARTED = setOf("WAITING_APPROVAL", "WAITING_INPUT", "QUEUED")

    fun isDenial(output: String): Boolean = output.startsWith(DENIED_PREFIX)

    fun validated(millis: Long): Long = millis.also { require(it in MINIMUM_MILLIS..MAXIMUM_MILLIS) { "Approval window must be 1 to 60 minutes." } }

    /** Why the master refused or the window passed: a revoked requester is reported as access ending, not as a denial. */
    fun reason(allow: Boolean, authorized: Boolean): String = if (!authorized) REVOKED else if (!allow) DENIED else EXPIRED

    fun expired(run: ToolRun, now: Long, windowMillis: Long): Boolean = now - run.createdAt >= windowMillis

    /** Cancels a call. A call that never started gets a reason the model reads; a running call only becomes cancelled. */
    fun cancel(run: ToolRun, reason: String, windowMillis: Long) {
        val notStarted = run.state in NOT_STARTED
        run.state = "CANCELLED"
        if (!notStarted) return
        val target = run.arguments["path"]?.let { " on $it" }.orEmpty()
        run.error = when (reason) {
            DENIED -> "$DENIED_PREFIX${run.tool}$target. Nothing was changed; do not say that it was done. Do not request the same action again in this turn unless the user asks."
            EXPIRED -> "No answer within ${windowMillis / 60_000} minutes, so ${run.tool}$target did not run. Nothing was changed."
            else -> "Access to ${run.tool}$target ended before it ran. Nothing was changed."
        }
    }
}
