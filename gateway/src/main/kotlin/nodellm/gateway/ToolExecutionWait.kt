package nodellm.gateway

import nodellm.core.*

/** States in which the run waits for the person, not for the work: the run budget is paused. */
internal val PERSON_WAITS = setOf("WAITING_APPROVAL", "WAITING_INPUT")

/** Waits until a tool run ends, publishing its approval and input waits; a run without a result is a failed execution. */
internal fun awaitToolExecution(tools: ToolBroker, run: ConversationRun, id: String, update: (ConversationRun.() -> Unit) -> Unit,
                                checkActive: () -> Unit): ToolExecution {
    var priorState = ""
    while (true) {
        checkActive()
        val result = tools.result(run.identity, id) ?: error("Tool permission revoked")
        val state = result["state"] as String
        if (state != priorState) {
            priorState = state
            // Any state change ends the previous person-wait first, so the run budget resumes before the next wait starts.
            update {
                this.state = when (state) { "WAITING_APPROVAL" -> "WAITING_APPROVAL"; "WAITING_INPUT" -> "WAITING_USER"; else -> "WAITING_TOOL" }
                if (state in PERSON_WAITS) pauseForPerson() else resumeAfterPerson()
                event("tool_state", mapOf("runId" to id, "state" to state))
            }
        }
        if (state in setOf("COMPLETED", "FAILED", "CANCELLED")) return result["result"] as? ToolExecution
            ?: ToolExecution(result["error"]?.toString() ?: "Tool cancelled, denied or expired: no result is available.", failed = true,
                metadata = mapOf("cancelled" to (state == "CANCELLED")))
        Thread.sleep(50)
    }
}
