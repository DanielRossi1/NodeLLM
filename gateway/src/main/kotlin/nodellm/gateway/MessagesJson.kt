package nodellm.gateway

import nodellm.core.FinishReason
import nodellm.core.GenerationOutcome

/** Messages API responses and SSE events for the text subset. */
object MessagesJson {
    fun result(session: CompletionSession, text: String, outcome: GenerationOutcome?): Map<String, Any?> =
        mapOf("id" to "msg_${session.id}", "type" to "message", "role" to "assistant", "model" to session.model,
            "content" to listOf(mapOf("type" to "text", "text" to text)), "stop_reason" to reason(session, outcome),
            "stop_sequence" to session.matchedStop, "usage" to usage(outcome))

    private fun reason(session: CompletionSession, outcome: GenerationOutcome?) = when {
        session.matchedStop != null -> "stop_sequence"
        outcome?.reason == FinishReason.LENGTH || outcome?.reason == FinishReason.REPETITION || outcome?.reason == FinishReason.LOW_MEMORY -> "max_tokens"
        outcome?.reason == FinishReason.STOP -> "end_turn"
        else -> error("Message did not terminate successfully")
    }
    private fun usage(outcome: GenerationOutcome?) =
        mapOf("input_tokens" to (outcome?.promptTokens ?: 0), "output_tokens" to (outcome?.completionTokens ?: 0))

    class Sse : SseFormat {
        override fun start(session: CompletionSession) = listOf(
            sseEvent("message_start", mapOf("type" to "message_start", "message" to mapOf("id" to "msg_${session.id}",
                "type" to "message", "role" to "assistant", "model" to session.model, "content" to emptyList<Any>(),
                "usage" to mapOf("input_tokens" to 0, "output_tokens" to 0)))),
            sseEvent("content_block_start", mapOf("type" to "content_block_start", "index" to 0,
                "content_block" to mapOf("type" to "text", "text" to ""))))
        override fun delta(session: CompletionSession, text: String) = listOf(sseEvent("content_block_delta",
            mapOf("type" to "content_block_delta", "index" to 0, "delta" to mapOf("type" to "text_delta", "text" to text))))
        override fun finish(session: CompletionSession, outcome: GenerationOutcome?) = listOf(
            sseEvent("content_block_stop", mapOf("type" to "content_block_stop", "index" to 0)),
            sseEvent("message_delta", mapOf("type" to "message_delta",
                "delta" to mapOf("stop_reason" to reason(session, outcome), "stop_sequence" to session.matchedStop),
                "usage" to usage(outcome))),
            sseEvent("message_stop", mapOf("type" to "message_stop")))
        override fun failure(code: String, message: String) = listOf(sseEvent("error",
            mapOf("type" to "error", "error" to mapOf("type" to "api_error", "message" to message, "code" to code))))
    }
}
