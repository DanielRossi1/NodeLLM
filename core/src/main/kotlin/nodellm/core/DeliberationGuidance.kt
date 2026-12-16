package nodellm.core

/**
 * Request-local guidance. [decisionRubric] is the one rule for the first action (search, ask, compute or answer); the harness
 * carries it in the stable system prompt, so its text depends only on the offered tools. [depth] depends on the chosen effort
 * and travels with the user turn (see [TurnTail]).
 */
object DeliberationGuidance {
    /**
     * Used once, by [NodeInstructions.harness]. Each sentence names only a tool this turn offers: the web sentences depend on
     * search and fetch separately, and the ask step on user.ask. After one question was asked, no fallback invites another in reply.
     */
    fun decisionRubric(canAsk: Boolean, canSearch: Boolean, canFetch: Boolean, questionAsked: Boolean, canCode: Boolean = false,
                       canCalc: Boolean = false): String = listOf(
        if (canAsk) "Honor an explicit request to ask the user: ask it." else null,
        "Choose the first action this way.",
        if (canFetch) "Read a URL: if the user gives a URL or names a page, call web.fetch on it first" + (if (canSearch) ", not web.search" else "") + "." else null,
        if (canSearch) "Search: " + (if (canFetch) "when no URL is known, call web.search, then web.fetch to read a result" else "call web.search") +
            ", when the answer depends on facts that may have changed, on a named entity or number you cannot know reliably, or when the user asks you to check or look something up online."
        else "You cannot search the web in this chat: say so when an answer depends on current facts.",
        when {
            canAsk -> "Ask: when the request is underspecified and two or more materially different answers are plausible, call user.ask once, " +
                "with three short choices, before answering; batch related details into one question. After calling it, write nothing else in that step."
            questionAsked -> null
            else -> "Ask: if an essential fact is missing, ask the focused question in your reply."
        },
        computeLine(canCode, canCalc) + " Answer directly: greetings, definitions, " +
            "translations, stable general knowledge and simple creative requests. If the user asks why you did not search or ask, say which tools " +
            "this chat offers and what you did instead.",
    ).filterNotNull().joinToString(" ")
    /** math.calc is named only when this turn offers it; the code tool then keeps counting and dates. */
    private fun computeLine(canCode: Boolean, canCalc: Boolean): String = if (canCalc)
        "Compute: when math.calc is offered, call it for arithmetic" + (if (canCode) ", and a code tool for counting or dates." else ".")
        else "Compute: when a code tool is offered, call it for exact arithmetic, counting or dates."
    /** Every effort scales thinking to the request: a greeting got 233-455 reasoning tokens on the phone at medium. */
    private const val SCALE = " For greetings and short questions, think in one or two sentences. ${TurnTail.LANGUAGE}"
    /** Plain instructions only: no effort labels or headings, so the model has nothing to copy back into its answer. */
    fun depth(effort: String): String = when(effort) {
        "low" -> "Think briefly. When a listed tool gives the exact result, call it before you answer. Decide the first action (search, ask, compute or answer) by the rules before you write.$SCALE"
        "medium" -> "Check the necessary steps, then answer or act.$SCALE"
        "high", "auto" -> "Check hard steps and key evidence, then answer or act; stop comparing once the next action is clear.$SCALE"
        else -> throw IllegalArgumentException("Unknown thinking effort")
    }
}
