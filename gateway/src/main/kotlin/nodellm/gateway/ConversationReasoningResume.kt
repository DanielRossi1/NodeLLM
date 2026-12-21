package nodellm.gateway

import nodellm.core.*

/** A step that ends inside its reasoning with no visible text resumes with thinking off ("low", the switch a SHORT turn uses),
 *  with a note of where the reasoning had got to. At most [ATTEMPTS] resumes per run; after them the run fails as before. */
internal object ConversationReasoningResume {
    const val ATTEMPTS = 2
    private const val TAIL_CHARACTERS = 600

    fun applies(run: ConversationRun, reason: FinishReason, text: String): Boolean = reason == FinishReason.LENGTH && text.isBlank() &&
        run.progress.reasoningResumes < ATTEMPTS && run.steps + 1 < run.maximumSteps &&
        run.remainingTokens() >= floor(run)

    /** Output a resume needs: the chat run's own answer reserve, else room for one more complete call. */
    private fun floor(run: ConversationRun): Int = run.answerReserve.takeIf { it > 0 } ?: ConversationPresentation.MINIMUM_RETRY_TOKENS

    fun resume(run: ConversationRun, reasoning: String) {
        run.progress.reasoningResumes++
        run.progress.reasoningOff = true
        run.transcript += ChatMessage("user", note(reasoning))
        run.event("reasoning_resumed", mapOf("step" to run.steps, "attempt" to run.progress.reasoningResumes))
    }

    fun note(reasoning: String): String {
        val tail = reasoning.trim().takeLast(TAIL_CHARACTERS).let { if (it.firstOrNull()?.isLowSurrogate() == true) it.drop(1) else it }
        return "The previous step ran out of output while still reasoning. Where it had got to: \"$tail\". " +
            "Thinking is off for this step: act on what is known and answer briefly."
    }
}
