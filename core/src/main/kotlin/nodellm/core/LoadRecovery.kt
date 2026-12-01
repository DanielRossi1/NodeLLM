package nodellm.core

/** What the next start does with a model load that an earlier process did not finish. [notice] is shown in the Models page. */
enum class LoadRecoveryVerdict(val notice: String?) {
    AUTO_LOAD(null),
    OUT_OF_MEMORY("The last model load was stopped by the system (out of memory). Load the model again from Models."),
    CRASHED("The last model load crashed. Load the model again from Models."),
    INTERRUPTED("The last model load was interrupted. Load the model again from Models."),
    REPEATED("The last model load was interrupted twice in a row, so it was not loaded automatically. Load the model again from Models.");

    /** A skipped load is never restored without the master's choice; an auto-load is restored as before. */
    val skipsLoad: Boolean get() = notice != null
}

object LoadRecovery {
    /** Interruptions of one file in a row that stop the automatic restore. */
    const val INTERRUPTIONS_BEFORE_SKIP = 2

    /**
     * Decides the restore of the interrupted [load]. [exits] is null when the platform cannot report exits (API below 30):
     * the cause is unknown, so the load is skipped as before. [priorInterruptions] counts earlier interruptions of the same file.
     */
    fun decide(load: InterruptedLoad, exits: List<ProcessExit>?, priorInterruptions: Int): LoadRecoveryVerdict {
        if (exits == null) return LoadRecoveryVerdict.INTERRUPTED
        return when (exitFor(load, exits)?.reason) {
            ExitReason.LOW_MEMORY -> LoadRecoveryVerdict.OUT_OF_MEMORY
            ExitReason.CRASH -> LoadRecoveryVerdict.CRASHED
            else -> if (priorInterruptions + 1 >= INTERRUPTIONS_BEFORE_SKIP) LoadRecoveryVerdict.REPEATED else LoadRecoveryVerdict.AUTO_LOAD
        }
    }

    /**
     * The exit that ended [load]: the earliest one at or after its start. A record without a start time (older build)
     * matches the newest exit, because the list is only the most recent exits.
     */
    fun exitFor(load: InterruptedLoad, exits: List<ProcessExit>): ProcessExit? {
        val started = load.startedAtMillis ?: return exits.maxByOrNull { it.timestampMillis }
        return exits.filter { it.timestampMillis >= started }.minByOrNull { it.timestampMillis }
    }
}
