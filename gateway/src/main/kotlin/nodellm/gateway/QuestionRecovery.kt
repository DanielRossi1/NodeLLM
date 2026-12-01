package nodellm.gateway

import nodellm.core.ChatMessage
import nodellm.core.ToolCall

/** Preserve the parser-visible model prose when adding a synthetic recovered question. */
internal object QuestionRecovery {
    fun record(run: ConversationRun, prose: String, call: ToolCall) {
        run.transcript += ChatMessage("assistant", prose)
        QuestionTranscript.render(run.protocol, call)?.let { run.transcript += ChatMessage("assistant", it) }
        run.output = prose
    }
}
