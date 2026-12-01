package nodellm.gateway

/**
 * The gateway side of the SHORT-turn tool block. The native sampler bans only the openings that are one token, so a call
 * can still be parsed from a blocked turn (for example "<function=" in Qwen XML). Such calls are removed here and reported
 * as refused, so nothing runs whatever the sampler did.
 */
internal object ShortTurnCalls {
    const val REFUSAL = "Tool calls are not allowed for this short turn; the call was not executed."

    /** A parsed turn of a blocked request keeps its text and loses its calls; each removed call is reported as a refusal. */
    fun refuse(turn: ModelTurn, blocked: Boolean): ModelTurn {
        if (!blocked || turn.calls.isEmpty()) return turn
        return turn.copy(calls = emptyList(), refusals = turn.refusals + REFUSAL)
    }
}
