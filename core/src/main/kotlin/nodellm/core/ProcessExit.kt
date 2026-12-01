package nodellm.core

/**
 * Why a process ended, reduced to the causes that decide how an interrupted model load is recovered.
 * The numbers are android.app.ApplicationExitInfo.REASON_* values (API 30); core stays free of Android types.
 */
enum class ExitReason {
    LOW_MEMORY, CRASH, USER_STOPPED, PACKAGE_UPDATED, EXIT_SELF, OTHER;

    companion object {
        const val REASON_EXIT_SELF = 1
        const val REASON_SIGNALED = 2
        const val REASON_LOW_MEMORY = 3
        const val REASON_CRASH = 4
        const val REASON_CRASH_NATIVE = 5
        const val REASON_USER_REQUESTED = 10
        const val REASON_USER_STOPPED = 11
        const val REASON_PACKAGE_UPDATED = 16

        /** ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE: background tiers the low-memory killer takes first. */
        const val LOW_MEMORY_IMPORTANCE = 300

        /**
         * A signal kill counts as memory only from a background importance; the platform does not name the killer.
         * Crashes, user stops, updates and self exits are classified by their own reason; anything else is OTHER.
         */
        fun fromPlatform(reason: Int, importance: Int): ExitReason = when (reason) {
            REASON_LOW_MEMORY -> LOW_MEMORY
            REASON_SIGNALED -> if (importance >= LOW_MEMORY_IMPORTANCE) LOW_MEMORY else OTHER
            REASON_CRASH, REASON_CRASH_NATIVE -> CRASH
            REASON_USER_REQUESTED, REASON_USER_STOPPED -> USER_STOPPED
            REASON_PACKAGE_UPDATED -> PACKAGE_UPDATED
            REASON_EXIT_SELF -> EXIT_SELF
            else -> OTHER
        }
    }
}

/** One process exit of this app, timestamped in epoch milliseconds like ApplicationExitInfo.getTimestamp(). */
data class ProcessExit(val timestampMillis: Long, val reason: ExitReason)

/** Recent exits of this app, newest first; null when the platform cannot report them (before API 30). */
fun interface ProcessExitSource {
    fun recent(): List<ProcessExit>?
}
