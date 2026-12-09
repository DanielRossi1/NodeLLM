package nodellm.core

/** What the engine gives back when Android asks for memory. Values are shared with native code (nativeTrim). */
enum class TrimLevel(val code: Int) {
    /** Drop caches that are rebuilt on demand: prefix RAM tier, histories, unused KV tail, malloc arenas. */
    SOFT(1),
    /** SOFT plus the compute step and the context buffers; the next request recreates them (a few hundred MiB back at idle). */
    HARD(2)
}

/** Maps ComponentCallbacks2 trim levels to a [TrimLevel]; the engine is never trimmed while it serves a request. */
object TrimPolicy {
    const val RUNNING_LOW = 10
    const val RUNNING_CRITICAL = 15
    const val BACKGROUND = 40
    const val MODERATE = 60

    /**
     * Null when nothing should be released: RUNNING_MODERATE (5) and UI_HIDDEN (20) are not memory pressure on this node.
     * RUNNING_LOW/CRITICAL (10, 15) and the background levels (40, 60, 80) release caches; at idle, CRITICAL and MODERATE+ release the context too.
     */
    fun levelFor(androidLevel: Int, idle: Boolean): TrimLevel? = when {
        androidLevel >= MODERATE || androidLevel == RUNNING_CRITICAL -> if (idle) TrimLevel.HARD else TrimLevel.SOFT
        androidLevel >= BACKGROUND || androidLevel == RUNNING_LOW -> TrimLevel.SOFT
        else -> null
    }
}
