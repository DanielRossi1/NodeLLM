package nodellm.gateway

import nodellm.core.GenerationOutcome

/** Wire format of one streamed completion; each call returns complete SSE frames. */
interface SseFormat {
    fun start(session: CompletionSession): List<String>
    fun delta(session: CompletionSession, text: String): List<String>
    fun finish(session: CompletionSession, outcome: GenerationOutcome?): List<String>
    fun failure(code: String, message: String): List<String>
}

internal fun sseData(value: Any): String = "data: " + Reply.json(200, value).body + "\n\n"
internal fun sseEvent(name: String, value: Any): String = "event: $name\n" + sseData(value)

/** Chat Completions chat.completion.chunk frames terminated by [DONE]. */
class ChatCompletionSse(private val includeUsage: Boolean) : SseFormat {
    override fun start(session: CompletionSession) =
        listOf(sseData(CompletionJson.chunk(session.id, session.created, session.model, mapOf("role" to "assistant"))))
    override fun delta(session: CompletionSession, text: String) =
        listOf(sseData(CompletionJson.chunk(session.id, session.created, session.model, mapOf("content" to text))))
    override fun finish(session: CompletionSession, outcome: GenerationOutcome?) =
        listOf(sseData(CompletionJson.chunk(session.id, session.created, session.model, emptyMap(), outcome, true))) +
            (if (includeUsage) listOf(sseData(CompletionJson.usageChunk(session.id, session.created, session.model, outcome))) else emptyList()) +
            "data: [DONE]\n\n"
    override fun failure(code: String, message: String) =
        listOf("data: " + Reply.error(502, code, message).body + "\n\n", "data: [DONE]\n\n")
}
