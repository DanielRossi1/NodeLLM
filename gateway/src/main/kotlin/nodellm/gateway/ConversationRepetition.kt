package nodellm.gateway

/** A turn that the output guard stopped because the model repeated itself: the text before the repeated part is kept and the run
 *  goes on as after a normal stop. Only a second such turn in a row fails the run. */
internal object ConversationRepetition {
    /** Answer shown when a repetition left no visible text; the final gate's notes follow it. */
    const val STOPPED_ANSWER = "Stopped: the model repeated itself."
    const val FAILED_TWICE = "The model kept repeating itself in two steps in a row and was stopped. Try again or lower the thinking effort."
    private val opening = Regex("(?i)<\\s*(function|tool_call)\\b")

    /** The output before its first repeated call: the segment from each call opening to the next one, and the first opening whose
     *  segment is followed by an identical one is cut there, so no copy of the loop is kept. Output without a repeated call is kept whole. */
    fun keep(raw: String): String {
        val starts = opening.findAll(raw).map { it.range.first }.toList()
        val segments = starts.mapIndexed { index, start -> raw.substring(start, starts.getOrElse(index + 1) { raw.length }).trim() }
        val first = segments.indices.firstOrNull { index -> index + 1 < segments.size && segments[index] == segments[index + 1] } ?: return raw
        return raw.substring(0, starts[first])
    }
}
