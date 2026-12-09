package nodellm.gateway

/**
 * A tool result identical to one the run already returned. The first repeat is shown as it is; from the second occurrence the
 * model reads a label saying the result will not change, so it can finish from what it has. Tools close only after the second
 * labelled occurrence ([CLOSE_AT]). A result that keeps changing is never labelled and never closes the tools.
 */
internal object RepeatedResults {
    /** Occurrence count at which the tools close: occurrences 2 and 3 are labelled, so the second labelled repeat closes. */
    const val CLOSE_AT = 3
    /** First occurrence that carries the label. */
    const val LABEL_FROM = 2

    /** The model-facing text of occurrence [occurrence] (1 for the first) of the result of [tool]. */
    fun annotate(tool: String, text: String, occurrence: Int): String =
        if (occurrence < LABEL_FROM) text
        else text + "\n\n[$tool returned exactly this $occurrence times; it will not change. Continue from what you have and finish the task.]"

    /** True when the tools close after this occurrence. */
    fun closes(occurrence: Int): Boolean = occurrence >= CLOSE_AT
}
