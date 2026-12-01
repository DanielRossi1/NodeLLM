package nodellm.gateway

/**
 * Text shown when a step ends without an answer. The user always learns what happened and what to do next; an empty
 * or generic reply does not explain whether a tool ran.
 */
internal object ConversationNoAnswer {
    /** A step that produced no text and no call. */
    const val EMPTY = "The model returned no text for this step. Send the message again; if it repeats, lower the thinking effort."

    /** A short turn whose only output was refused calls: nothing ran, and the refusal reason is kept when the parser gave one. */
    fun refused(refusals: List<String>): String {
        val reason = refusals.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.take(200)
        return "The model asked for a tool, but nothing was run" + (reason?.let { " ($it)" }.orEmpty()) +
            ". Send your request again, or ask for the answer without tools."
    }
}
