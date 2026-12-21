package nodellm.gateway

/**
 * Whether the HTTP client of the request running on this thread is still connected. The transport adapter supplies a probe when
 * it can tell (the phone checks the socket); routes that block a worker while a job runs poll [connected] and cancel the job when
 * the client went away. Without a probe the client counts as connected, so a route behaves as before and only the timeout ends it.
 */
object ClientPresence {
    private val probe = ThreadLocal<(() -> Boolean)?>()

    internal fun <T> with(connected: () -> Boolean, clock: () -> Long = { System.nanoTime() / 1_000_000 }, block: () -> T): T {
        val previous = probe.get()
        probe.set(ThrottledProbe(connected, clock))
        try { return block() } finally { if (previous == null) probe.remove() else probe.set(previous) }
    }

    /** True while the client may still read the answer. A failing probe is read as gone. */
    fun connected(): Boolean = probe.get()?.let { runCatching(it).getOrDefault(false) } ?: true

    /** Interval of the liveness polls of a blocked request. */
    const val POLL_MILLIS = 500L

    /**
     * Calls [poll] (given the milliseconds it may block, at most [POLL_MILLIS]) until it returns a value, [totalMillis] pass or the
     * client disconnects. A blocked route uses this instead of one long wait so it can stop the job it submitted when nobody reads.
     */
    fun <T : Any> await(totalMillis: Long, poll: (Long) -> T?): Wait<T> {
        val end = System.nanoTime() + totalMillis * 1_000_000
        while (true) {
            val remaining = (end - System.nanoTime()) / 1_000_000
            if (remaining <= 0) return Wait.TimedOut
            poll(minOf(POLL_MILLIS, remaining))?.let { return Wait.Ready(it) }
            if (!connected()) return Wait.ClientGone
        }
    }
}

sealed interface Wait<out T> {
    data class Ready<T>(val value: T) : Wait<T>
    data object TimedOut : Wait<Nothing>
    data object ClientGone : Wait<Nothing>
}

/**
 * One request's probe, rate limited: the transport's check may cost a socket read, and a route can ask once per streamed token. A
 * "connected" answer is reused for [ClientPresence.POLL_MILLIS]; "gone" is final.
 */
internal class ThrottledProbe(private val probe: () -> Boolean, private val clock: () -> Long) : () -> Boolean {
    private var checkedAt: Long? = null
    private var gone = false
    override fun invoke(): Boolean {
        if (gone) return false
        val now = clock()
        val last = checkedAt
        if (last != null && now - last < ClientPresence.POLL_MILLIS) return true
        checkedAt = now
        gone = !probe()
        return !gone
    }
}

/** Answer for a request whose client left: nobody reads it, the status only names the cause in logs and tests. */
internal fun clientGone(): Reply = Reply.error(503, "CLIENT_DISCONNECTED", "The client disconnected, so the job was cancelled.")
