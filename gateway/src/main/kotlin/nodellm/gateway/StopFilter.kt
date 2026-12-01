package nodellm.gateway

/**
 * Applies client stop sequences to streamed text. Holds back the shortest tail that could still start
 * a stop sequence, never splits a surrogate pair, and reports the first match across chunk boundaries.
 */
class StopFilter(private val stops: List<String>) {
    private var held = ""
    var stopped = false
        private set
    /** The stop sequence that ended the text, if any. */
    var matched: String? = null
        private set
    private val keep = (stops.maxOfOrNull { it.length } ?: 1) - 1

    init { validate(stops) }

    companion object {
        fun validate(stops: List<String>) {
            if (stops.size > 4 || stops.any { it.isEmpty() || it.length > 128 || '\u0000' in it })
                throw InvalidField("\"stop\" accepts up to 4 non-empty strings of at most 128 characters, without NUL characters.")
        }
    }

    /** Text that is safe to emit now; after a match the rest of the generation is discarded. */
    fun accept(text: String): String {
        if (stopped) return ""
        val combined = held + text
        val hit = stops.mapNotNull { stop -> combined.indexOf(stop).takeIf { it >= 0 }?.let { it to stop } }.minByOrNull { it.first }
        if (hit != null) { stopped = true; matched = hit.second; held = ""; return combined.substring(0, hit.first) }
        var split = maxOf(0, combined.length - keep)
        if (split in 1 until combined.length && combined[split - 1].isHighSurrogate()) split--
        held = combined.substring(split)
        return combined.substring(0, split)
    }

    /** Remaining held text once the generation ended without a match. */
    fun finish(): String = held.also { held = "" }
}
