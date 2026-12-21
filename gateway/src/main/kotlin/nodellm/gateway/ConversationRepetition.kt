package nodellm.gateway

/** A turn that the output guard stopped because the model repeated itself: the text before the repeated part is kept and the run
 *  goes on as after a normal stop. Only a second such turn in a row fails the run. */
internal object ConversationRepetition {
    /** Answer shown when a repetition left no visible text; the final gate's notes follow it. */
    const val STOPPED_ANSWER = "Stopped: the model repeated itself."
    const val FAILED_TWICE = "The model kept repeating itself in two steps in a row and was stopped. Try again or lower the thinking effort."
    private val opening = Regex("(?i)<\\s*(function|tool_call)\\b")

    /** The output before its first repeated call: the segment from each call opening to the next one, and the first opening whose
     *  segment is followed by an identical one is cut there, so no copy of the loop is kept. Plain prose that loops is cut the same way
     *  ([withoutProseLoop]). Output without a repeat is kept whole. */
    fun keep(raw: String): String {
        val starts = opening.findAll(raw).map { it.range.first }.toList()
        val segments = starts.mapIndexed { index, start -> raw.substring(start, starts.getOrElse(index + 1) { raw.length }).trim() }
        val first = segments.indices.firstOrNull { index -> index + 1 < segments.size && segments[index] == segments[index + 1] } ?: return withoutProseLoop(raw)
        return raw.substring(0, starts[first])
    }

    private val unit = Regex("[^\\n]*?[.!?:;]+(?=\\s|$)|[^\\n]+")
    private const val MINIMUM_BLOCK = 8

    /** Prose whose sentences or lines repeat in a row: the first occurrence is kept and every copy after it dropped. The earliest repeat
     *  wins, then the shortest block, so a one-sentence loop and a paragraph loop both leave a single copy. Prose without one is unchanged. */
    fun withoutProseLoop(raw: String): String {
        val units = unit.findAll(raw).map { it.range.first to it.value.trim() }.filter { it.second.isNotEmpty() }.toList()
        for (index in units.indices) for (length in 1..(units.size - index) / 2) {
            val block = units.subList(index, index + length).map { it.second }
            if (block.sumOf { it.length } < MINIMUM_BLOCK || block != units.subList(index + length, index + 2 * length).map { it.second }) continue
            return raw.substring(0, units[index + length].first).trimEnd()
        }
        return raw
    }
}
