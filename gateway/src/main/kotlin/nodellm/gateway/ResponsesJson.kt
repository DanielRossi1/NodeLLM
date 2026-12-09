package nodellm.gateway

import nodellm.core.FinishReason
import nodellm.core.GenerationOutcome

/** Responses API objects and streaming events for one text message. */
object ResponsesJson {
    private val incomplete = setOf(FinishReason.LENGTH, FinishReason.REPETITION, FinishReason.LOW_MEMORY)
    fun result(session: CompletionSession, text: String, outcome: GenerationOutcome?): Map<String, Any?> =
        response(session, if (outcome?.reason in incomplete) "incomplete" else "completed", listOf(item(session, text, "completed")), outcome)

    private fun response(session: CompletionSession, status: String, output: List<Any>, outcome: GenerationOutcome?) = buildMap<String, Any?> {
        put("id", "resp_${session.id}"); put("object", "response"); put("created_at", session.created); put("status", status)
        put("model", session.model); put("output", output)
        if (status == "incomplete") put("incomplete_details", mapOf("reason" to "max_output_tokens"))
        val input = outcome?.promptTokens; val generated = outcome?.completionTokens
        if (input != null && generated != null) put("usage", mapOf("input_tokens" to input, "output_tokens" to generated, "total_tokens" to input + generated))
    }
    private fun item(session: CompletionSession, text: String?, status: String) = mapOf("type" to "message", "id" to "msg_${session.id}",
        "status" to status, "role" to "assistant", "content" to if (text == null) emptyList() else listOf(part(text)))
    private fun part(text: String) = mapOf("type" to "output_text", "text" to text, "annotations" to emptyList<Any>())

    /** Event order of the official stream; each frame carries an increasing `sequence_number`. */
    class Sse : SseFormat {
        private var sequence = 0
        private val text = StringBuilder()
        private fun event(type: String, fields: Map<String, Any?>) = sseEvent(type, mapOf("type" to type, "sequence_number" to sequence++) + fields)
        private fun position(session: CompletionSession) = mapOf("item_id" to "msg_${session.id}", "output_index" to 0, "content_index" to 0)

        override fun start(session: CompletionSession) = listOf(
            event("response.created", mapOf("response" to response(session, "in_progress", emptyList(), null))),
            event("response.output_item.added", mapOf("output_index" to 0, "item" to item(session, null, "in_progress"))),
            event("response.content_part.added", position(session) + ("part" to part(""))))
        override fun delta(session: CompletionSession, text: String): List<String> {
            this.text.append(text)
            return listOf(event("response.output_text.delta", position(session) + ("delta" to text)))
        }
        override fun finish(session: CompletionSession, outcome: GenerationOutcome?): List<String> {
            val final = text.toString()
            return listOf(event("response.output_text.done", position(session) + ("text" to final)),
                event("response.content_part.done", position(session) + ("part" to part(final))),
                event("response.output_item.done", mapOf("output_index" to 0, "item" to item(session, final, "completed"))),
                event(if (outcome?.reason in incomplete) "response.incomplete" else "response.completed", mapOf("response" to result(session, final, outcome))))
        }
        override fun failure(code: String, message: String) = listOf(event("error", mapOf("code" to code, "message" to message)))
    }
}
