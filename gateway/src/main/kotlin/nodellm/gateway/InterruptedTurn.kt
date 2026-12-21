package nodellm.gateway

import nodellm.core.ChatMessage
import nodellm.core.Identity

/**
 * A stopped model turn keeps what it had written: the visible prose becomes the run's answer and an assistant turn of its transcript,
 * so the next message continues from it. Reasoning stays in its own field; an unfinished or unexecuted tool call is cut away, never
 * kept as text a later step could mistake for a call. A turn with no visible text keeps nothing: no answer, no empty message.
 */
internal object InterruptedTurn {
    /** Raw streamed text of [job] as far as it got; null when the job is unknown. Never throws: a stop must always complete. */
    fun streamed(jobs: JobEngine, identity: Identity, job: String): String? =
        runCatching { jobs.result(identity, job)?.get("output") as? String }.getOrNull()

    /**
     * The visible prose of a partial turn: after the reasoning block, without call markup (complete or not) or protocol tags. When the template
     * pre-opened the reasoning block ([prefilled]) and its closing marker has not been written yet, everything so far is still reasoning: nothing is visible.
     */
    fun visible(raw: String, prefilled: Boolean): String {
        val text = raw.trim(); val close = ReasoningText.prefixEnd(text, prefilled)
        if (close < 0 && prefilled) return ""
        val afterReasoning = if (close >= 0) text.substring(close + ReasoningText.CLOSE.length) else if (text.startsWith(ReasoningText.OPEN)) "" else text
        // The call is cut before orphan tags are stripped, so its markup can never leave arguments behind as prose.
        return ReasoningText.answer(ProtocolMarkers.beforeCall(afterReasoning) ?: afterReasoning).trim()
    }

    /** Reasoning written before the stop, or null. */
    private fun reasoning(raw: String, prefilled: Boolean): String? {
        val text = raw.trim(); val close = ReasoningText.prefixEnd(text, prefilled)
        val body = if (close >= 0) text.substring(0, close) else if (prefilled || text.startsWith(ReasoningText.OPEN)) text else return null
        return body.removePrefix(ReasoningText.OPEN).trim().takeIf { it.isNotEmpty() }
    }

    /** Applies the partial turn to [run] (engine lock held, run not yet terminal). Returns whether anything was kept. */
    fun keep(run: ConversationRun, raw: String?): Boolean {
        val text = visible(raw ?: return false, run.reasoningPrefilled)
        if (text.isEmpty()) return false
        reasoning(raw, run.reasoningPrefilled)?.let { if (run.reasoning.size < 8) run.reasoning += it.take(16_384) }
        run.transcript += ChatMessage("assistant", text)
        run.output = listOf(run.output, text).filter { it.isNotBlank() }.joinToString("\n\n")
        run.interrupted = true
        run.event("interrupted", mapOf("characters" to text.length))
        return true
    }

    /** [keep] for text streamed by [job]; nothing when that turn is no longer the run's active one (it completed meanwhile, its text is already in the transcript). */
    fun keepStreamed(run: ConversationRun, job: String?, raw: String?): Boolean = job != null && run.activeJob == job && keep(run, raw)

    /**
     * A failed run with corrections shows the last draft it wrote instead of nothing. A stopped run never does: its kept text is
     * [keep]'s partial turn, and a draft shown there would look like a continuable answer ([continuable]) without being one.
     */
    fun draftFallback(run: ConversationRun, stopped: Boolean) {
        if (!stopped && run.responseCorrections > 0 && run.output.isBlank())
            run.output = ReasoningText.answer(run.transcript.lastOrNull { it.role == "assistant" }?.content.orEmpty())
    }

    /** A stopped run can be continued by a following message; so can a completed one. */
    fun continuable(state: String?, interrupted: Boolean): Boolean = state == "COMPLETED" || state == "CANCELLED" && interrupted
}
