package nodellm.gateway

import nodellm.core.ChatMessage
import nodellm.core.VisualFormatting

/** A model's claim of success is not evidence that a requested visual artifact exists. No new attempt is started. */
internal object ConversationCompletion {
    fun finish(run: ConversationRun, raw: String, answer: String) {
        val kind = VisualFormatting.kind(run.request.messages.lastOrNull { it.role == "user" }?.content ?: "")
        run.transcript += ChatMessage("assistant", raw)
        run.output = listOf(run.output, answer).filter { it.isNotBlank() }.joinToString("\n\n")
        if (kind != null && !VisualPresentation.hasShape(answer, kind)) {
            run.state = "FAILED"
            run.error = "The model did not return a valid $kind. No $kind was created. Its response is preserved as text."
            run.event("response_format_failed", mapOf("kind" to kind))
        } else {
            run.state = "COMPLETED"
            run.event("completed")
        }
    }
}
