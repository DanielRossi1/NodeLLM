package nodellm.gateway

/** An MCP server that cannot be reached right now: calls and listings skip it until [Entry.until]. */
internal class McpUnavailable(serverName: String, retryInSeconds: Long, refused: Boolean = false) : IllegalStateException(
    if (refused) "server $serverName refused the credentials (retry in $retryInSeconds s)" else "server $serverName unreachable (retry in $retryInSeconds s)")

/**
 * Negative cache for unreachable MCP servers. Consecutive failures wait 60 s, then 2 min, then 5 min (the cap); a
 * successful connection or the master's retry clears the entry. Not thread-safe: the registry lock guards it.
 */
internal class McpBackoff(private val clock: () -> Long) {
    class Entry(val failures: Int, val until: Long, val refused: Boolean)
    private val entries = mutableMapOf<String, Entry>()

    /** Milliseconds until [id] may be dialled again; zero when it may. */
    fun remainingMillis(id: String): Long = entries[id]?.let { (it.until - clock()).coerceAtLeast(0L) } ?: 0L

    fun entry(id: String): Entry? = entries[id]

    /** True when the last failure was a refused credential (401 or 403), so the wait is for the master to fix the token. */
    fun refused(id: String): Boolean = entries[id]?.refused == true

    /** Records a failed connect; [refused] marks a server that answered 401 or 403. */
    fun failed(id: String, refused: Boolean) {
        val failures = (entries[id]?.failures ?: 0) + 1
        entries[id] = Entry(failures, clock() + delayMillis(failures), refused)
    }

    /**
     * A discovery deadline passed with no answer. The server is held back for the wait its next failure would earn, but no
     * failure is counted yet: the attempt still in flight counts once when it fails, so one incident never counts twice.
     */
    fun hold(id: String) {
        val failures = entries[id]?.failures ?: 0
        entries[id] = Entry(failures, clock() + delayMillis(failures + 1), refused = entries[id]?.refused == true)
    }

    fun clear(id: String) { entries.remove(id) }

    companion object {
        private val DELAYS_MILLIS = longArrayOf(60_000L, 120_000L, 300_000L)
        /** The wait after the [failures]-th consecutive failure; the last step is the cap. */
        fun delayMillis(failures: Int): Long = DELAYS_MILLIS[(failures - 1).coerceIn(0, DELAYS_MILLIS.lastIndex)]
    }
}
