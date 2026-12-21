package nodellm.gateway

import nodellm.core.*
import java.security.MessageDigest
import java.util.UUID

internal class ToolRun(val identity: Identity, val tool: String, val arguments: Map<String, String>, val createdAt: Long,
                       val mode: String = "policy",
                       /** Normalized URLs the conversation already showed (see [FetchProvenance]); empty means none. */
                       val trusted: Set<String> = emptySet(),
                       /** Argument names the server bound itself (project, chat, base token); the model never chose them. */
                       val bound: Set<String> = emptySet(),
                       /** Skills the chat selected; null when no selection applies. Only skills.read reads it. */
                       val selectedSkills: Set<String>? = null) {
    val id = UUID.randomUUID().toString()
    val request: ToolRequest
    var scheduled = false // Broker lock; keeps queued/running work live after a logical cancellation.
    fun outstanding() = !terminal() || scheduled
    var state = "WAITING_APPROVAL"
    var approval: Approval? = null
    var result: ToolExecution? = null
    var error: String? = null
    var confirmedVersion: Long? = null
    /** Path runs of code: the digest of the source approved; execution refuses any other source. Null for other runs. */
    var sourceDigest: String? = null
    /** Set by the broker for node tools without effects outside the conversation. */
    var readOnly = false
    /** Set when the master's run-without-asking setting approved this run at admission; no prompt was shown. Re-checked before it runs. */
    var standingApproval = false
    init {
        val canonical = CallKey.of(tool, arguments)
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray()).joinToString("") { "%02x".format(it) }
        // Existing inference scopes make callers eligible; master policy still decides every execution.
        request = ToolRequest(identity, id, tool, digest, identity.userId)
    }
    fun view(): Map<String, Any?> = mapOf("id" to id, "userId" to identity.userId, "clientId" to identity.clientId,
        "tool" to tool, "arguments" to arguments, "bound" to bound.sorted(), "questionChoices" to if(tool==UserQuestion.NAME)UserQuestion.choices(arguments) else null, "sourceDigest" to sourceDigest, "autoApproved" to standingApproval, "createdAt" to createdAt, "state" to state, "result" to result, "error" to error)
    fun terminal() = state in setOf("COMPLETED", "FAILED", "CANCELLED")
}
