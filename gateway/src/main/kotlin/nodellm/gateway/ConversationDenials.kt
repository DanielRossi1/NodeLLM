package nodellm.gateway

import nodellm.core.*

/** A call the master denied earlier in the same run is answered with the same refusal and is not submitted for approval again. */
internal object ConversationDenials {
    fun remember(run: ConversationRun, key: String, execution: ToolExecution) {
        if (execution.failed && ToolApprovalWindow.isDenial(execution.output)) run.deniedCalls[key] = execution.output
    }

    /** The tool message the model reads for a repeated, skipped call. */
    fun result(call: ToolCall, refusal: String): String = ModelJson.write(mapOf("tool" to call.name, "callId" to call.id,
        "failed" to true, "output" to refusal, "contentTrusted" to false))
}
