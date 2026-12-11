package nodellm.gateway

import nodellm.core.ChatMessage
import nodellm.core.ToolCall

/** At most [MAXIMUM] guide reads per run (one user turn). Later reads are refused without execution; the model answers instead. */
internal object SkillReadBudget {
    const val MAXIMUM = 2
    fun exhausted(run: ConversationRun, tool: String) = tool in setOf(BuiltinSkills.NAME, BuiltinSkills.RUN) && run.skillReads >= MAXIMUM
    /** Records the refusal in the run, as other rejected calls are recorded. Call inside the run update. */
    fun refuse(run: ConversationRun, call: ToolCall) {
        ConversationNoProgress.idle(run)
        run.transcript += ChatMessage("tool", "Skill read limit reached for this request: no more guides can be read. Answer with what you already have.", call.id, call.name)
        run.event("tool_rejected", mapOf("callId" to call.id, "tool" to call.name, "reason" to "Skill read limit; no execution"))
    }
}
