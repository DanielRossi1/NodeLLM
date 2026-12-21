package nodellm.gateway

/**
 * Output budget of one conversation run. Each model step gets one reply (the per-reply limit). Chat keeps that single budget
 * for the whole run; a Work run gets one step reply per model step, up to [WORK_RUN_CEILING] in total.
 */
internal object ConversationBudget {
    /** Largest total output of a Work run. The run deadline bounds its time; each step's prompt stays inside the context window. */
    const val WORK_RUN_CEILING = 65_536
    /** Smallest step reply of a Work run that the context rule may choose (see [stepReply]). */
    const val STEP_FLOOR = 1024

    /** Smallest chat run budget that holds an answer reserve: below it a reserve would be too small to answer in. */
    const val RESERVABLE_FROM = 640
    /** Largest answer reserve of a chat run. */
    const val ANSWER_RESERVE_CAP = 256

    /**
     * Output a chat run keeps back from its reasoning and tool steps, so a step cut inside its reasoning can still be resumed with thinking
     * off and a short answer always arrives: a tenth of the run budget, at most [ANSWER_RESERVE_CAP]; 0 for a run too small to split.
     */
    fun answerReserve(runTokens: Int): Int = if (runTokens < RESERVABLE_FROM) 0 else minOf(ANSWER_RESERVE_CAP, runTokens / 10)

    /** Total output of a run of [steps] steps of [replyTokens] each, or null when the run keeps one reply (chat). */
    fun runTokens(replyTokens: Int, steps: Int, work: Boolean): Int? {
        if (!work) return null
        return minOf(replyTokens.toLong() * steps, WORK_RUN_CEILING.toLong()).toInt().coerceAtLeast(replyTokens)
    }

    /**
     * Output reserved by one Work step: the reply limit, but at most a quarter of the loaded context (never below
     * [STEP_FLOOR]). Every step's prompt must fit beside it, so a run need not reserve the full reply in each step.
     * A null [contextSize] (model not known) keeps the reply limit.
     */
    fun stepReply(replyTokens: Int, contextSize: Int?): Int =
        if (contextSize == null) replyTokens else minOf(replyTokens, maxOf(STEP_FLOOR, contextSize / 4))
}
