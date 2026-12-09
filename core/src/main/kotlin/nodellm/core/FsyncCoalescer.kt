package nodellm.core

/** Decides when a progress journal write must be fsynced: at most once per interval, never while generation runs, always when forced. */
class FsyncCoalescer(private val intervalMillis: Long = INTERVAL_MILLIS) {
    private var last = Long.MIN_VALUE

    @Synchronized fun due(nowMillis: Long, generating: Boolean, force: Boolean = false): Boolean {
        if (!force && (generating || (last != Long.MIN_VALUE && nowMillis - last < intervalMillis))) return false
        last = nowMillis
        return true
    }

    companion object { const val INTERVAL_MILLIS = 2_000L }
}
