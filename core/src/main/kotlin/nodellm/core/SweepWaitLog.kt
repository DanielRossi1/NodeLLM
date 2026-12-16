package nodellm.core

/**
 * Decides which sweep-start polls are logged. A poll is logged when its state (the gate reason, plus the RAM hold for a memory
 * wait) differs from the last logged one, or, when [periodic] is set, once [intervalMillis] has passed since the last log, so a
 * long wait keeps a visible heartbeat without a line per poll. Pure: the caller supplies the clock.
 */
class SweepWaitLog(private val intervalMillis: Long = DEFAULT_INTERVAL_MILLIS) {
    private var loggedState: String? = null
    private var loggedAtMillis = 0L

    /** True when the poll at [nowMillis] in [state] should be logged; a true result records it as the last logged state. */
    fun shouldLog(nowMillis: Long, state: String, periodic: Boolean): Boolean {
        val due = loggedState != state || (periodic && nowMillis - loggedAtMillis >= intervalMillis)
        if (due) { loggedState = state; loggedAtMillis = nowMillis }
        return due
    }

    companion object {
        const val DEFAULT_INTERVAL_MILLIS = 30_000L
    }
}
