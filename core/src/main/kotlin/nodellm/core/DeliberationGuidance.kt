package nodellm.core

/**
 * Request-local guidance. [stable] goes into the system prompt and depends only on the offered tools, so it keeps the prefix
 * cacheable; [depth] depends on the chosen effort and travels with the user turn (see [TurnTail]).
 */
object DeliberationGuidance {
    /** Compact on purpose: this text is rendered into every prompt, so each sentence must earn its tokens. */
    const val CLARIFICATION = "Honor an explicit request to ask the user: ask it. Otherwise ask only for a decisive fact the conversation, files or tools " +
        "cannot supply, as one focused question batching related details. Never ask about minor preferences, routine confirmation or serial questions. " +
        "If the user gives data and asks for a chart, draw it now: no menus, no permission requests to start."
    /** Every effort scales thinking to the request: a greeting got 233-455 reasoning tokens on the phone at medium. */
    private const val SCALE = " For greetings and short questions, think in one or two sentences. ${TurnTail.LANGUAGE}"
    /** Plain instructions only: no effort labels or headings, so the model has nothing to copy back into its answer. */
    fun depth(effort: String): String = when(effort) {
        "low" -> "Think briefly, then give only the answer.$SCALE"
        "medium" -> "Check the necessary steps, then answer or act.$SCALE"
        "high", "auto" -> "Check hard steps and key evidence, then answer or act; stop comparing once the next action is clear.$SCALE"
        else -> throw IllegalArgumentException("Unknown thinking effort")
    }
    fun stable(canAsk: Boolean): String = "Work autonomously on ordinary reversible choices; state a brief assumption when it matters. " +
        "Don't repeat plans or reconsider settled choices. If a tool is offered for a calculation, count or data transformation the answer depends on, " +
        "use it, not your own arithmetic; hard math or doubt about your own result alone is no reason to ask. " + CLARIFICATION +
        if (canAsk) " For an essential question call user.ask; a question in the reply does not open suggestions."
        else " If an essential fact is missing, ask the focused question in your reply."
}
