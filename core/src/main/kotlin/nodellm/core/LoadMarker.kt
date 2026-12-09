package nodellm.core

/** A model load a previous process started and did not finish; [startedAtMillis] is null for a record written by an older build. */
data class InterruptedLoad(val fileName: String, val startedAtMillis: Long?)

/**
 * Records the model file whose native load is running and when it started. A process the system kills during a load
 * never clears the record, so the next start can tell that load was interrupted. The store must commit synchronously:
 * the record has to reach storage before the load starts. Consecutive interruptions of the same file are counted too.
 */
class LoadMarker(private val store: RememberedModel.Store) {
    /** Returns false when the record could not be stored; the caller then does not start the load. */
    fun begin(fileName: String, startedAtMillis: Long): Boolean {
        require(!fileName.contains(SEPARATOR)) { "A model file name cannot contain '$SEPARATOR'" }
        return store.write(KEY, "$startedAtMillis$SEPARATOR$fileName")
    }

    fun end(): Boolean = store.write(KEY, null)

    /** The load that did not finish in an earlier process, or null. */
    fun interrupted(): InterruptedLoad? {
        val raw = store.read(KEY)?.takeIf { it.isNotBlank() } ?: return null
        val separator = raw.indexOf(SEPARATOR)
        if (separator < 0) return InterruptedLoad(raw, null)
        return InterruptedLoad(raw.substring(separator + 1), raw.substring(0, separator).toLongOrNull())
    }

    /**
     * Consumes the unfinished load of [fileName] in ONE store transaction: the marker is cleared and the interruption count raised
     * together, so a crash between the two can never lose the count or leave a marker that is counted twice. Returns the load and
     * the count that held BEFORE this interruption, or null when the marker names another file or none exists.
     */
    fun takeInterrupted(fileName: String): Pair<InterruptedLoad, Int>? {
        val load = interrupted()?.takeIf { it.fileName == fileName } ?: return null
        val before = interruptions(fileName)
        store.writeAll(mapOf(KEY to null, STREAK_KEY to "$fileName$SEPARATOR${before + 1}"))
        return load to before
    }

    /** How many consecutive loads of [fileName] were interrupted; zero for any other file. */
    fun interruptions(fileName: String): Int {
        val raw = store.read(STREAK_KEY) ?: return 0
        val separator = raw.lastIndexOf(SEPARATOR)
        if (separator < 0 || raw.substring(0, separator) != fileName) return 0
        return raw.substring(separator + 1).toIntOrNull() ?: 0
    }

    /** Counts one more interruption of [fileName], resetting the count when another file was interrupted. */
    fun noteInterruption(fileName: String): Boolean = store.write(STREAK_KEY, "$fileName$SEPARATOR${interruptions(fileName) + 1}")

    /** Forgets the interruption count after a load of any model finished. */
    fun clearInterruptions(): Boolean = store.write(STREAK_KEY, null)

    companion object {
        const val KEY = "loading-model-file"
        const val STREAK_KEY = "interrupted-model-loads"
        private const val SEPARATOR = '|'
    }
}
