package nodellm.gateway

/**
 * The node's single live browser. One user at a time (a WebView process is heavy); budgets per session; cancellation closes it.
 * Tool calls arrive serially from the broker's worker, so each call only needs the lock for its own duration.
 */
class BrowserSessions(private val factory: () -> BrowserEngine, private val limits: BrowserLimits = BrowserLimits(),
                      private val clock: () -> Long = System::currentTimeMillis) : AutoCloseable {
    private class Live(val userId: String, val engine: BrowserEngine, val startedAt: Long) { var lastUse = startedAt; var pages = 0; var actions = 0; var url = "" }
    private var live: Live? = null

    /** Runs [action] on the caller's session, opening one when [create] and none is live. Page and action budgets are charged here. */
    @Synchronized internal fun <T> run(userId: String, create: Boolean, cancelled: () -> Boolean, action: (BrowserEngine) -> BrowserSnapshot, present: (BrowserSnapshot) -> T): T {
        val now = clock()
        live?.let { if (now - it.lastUse > limits.idleMillis || now - it.startedAt > limits.totalMillis) { endLive(); if (it.userId == userId && !create) throw BrowserFailure("The browser session ended (idle or time limit). Call browser.open again.") } }
        var session = live
        if (session != null && session.userId != userId) throw BrowserFailure("The browser is in use by another request. Try again later.")
        if (session == null) {
            if (!create) throw BrowserFailure("No page is open. Call browser.open with a URL first.")
            session = Live(userId, factory(), now).also { live = it }
        }
        if (session.actions >= limits.actions) throw BrowserFailure("Browser action limit reached (${limits.actions}). Call browser.close and answer from what you have read.")
        session.actions++; session.lastUse = now
        try {
            val snapshot = action(session.engine)
            if (snapshot.url != session.url) {
                session.url = snapshot.url
                if (++session.pages > limits.pages) { endLive(); throw BrowserFailure("Browser page limit reached (${limits.pages}). The session was closed; answer from what you have read.") }
            }
            return present(snapshot)
        } catch (error: Exception) {
            // A cancelled action leaves the page in an unknown state, so the session ends with it and its profile is erased.
            if (cancelled() || error !is BrowserFailure) endLive()
            throw error
        }
    }

    /** Ends the caller's session and erases its profile. True when one was open. */
    @Synchronized fun end(userId: String): Boolean = live?.takeIf { it.userId == userId }?.let { endLive(); true } ?: false
    @Synchronized fun active(): Boolean = live != null
    private fun endLive() { val session = live; live = null; runCatching { session?.engine?.close() } }
    @Synchronized override fun close() = endLive()
}
