package nodellm.core

data class ToolRequest(
    val identity: Identity,
    val conversationId: String,
    val tool: String,
    val argumentsDigest: String,
    val resourceOwner: String
)

data class Approval(
    val userId: String,
    val clientId: String,
    val conversationId: String,
    val tool: String,
    val argumentsDigest: String,
    val policyVersion: Long,
    val expiresAt: Long
)

/** Argument digests must include canonical arguments, destinations and resources. */
class ToolPolicy(initialRules: Map<String, Decision> = emptyMap(),
                 private val masterOnly: Set<String> = emptySet(),
                 private val persist: (Map<String, Decision>) -> Unit = {}) {
    private var version: Long = 0
    private val rules = initialRules.toMutableMap()
    @Synchronized fun versionStamp(): Long = version
    init { require(rules.keys.all { it.isNotBlank() }) }

    @Synchronized
    fun configure(actor: Identity, channel: Channel, tool: String, decision: Decision) {
        check(Access.mayAdminister(actor, channel)) { "Native master access required" }
        require(tool.isNotBlank())
        persist(rules + (tool to decision))
        rules[tool] = decision
        version++
    }

    @Synchronized
    fun rules(actor: Identity, channel: Channel): Map<String, Decision> {
        check(Access.mayAdminister(actor, channel)) { "Native master access required" }
        return rules.toMap()
    }

    @Synchronized
    fun decide(request: ToolRequest, approval: Approval? = null, now: Long): Decision {
        // Ownership only: per-tool scopes are not issued to keys, so a scope test here would be tautological
        // (callers construct requests with eligible identities; the broker checks eligibility separately).
        if (request.identity.userId != request.resourceOwner)
            return Decision.DENY
        // Shared credentials (such as MCP tokens) belong to the master: no other identity reaches these tools, whatever the rule.
        if (request.tool in masterOnly && request.identity.role != Role.MASTER) return Decision.DENY
        val decision = rules[request.tool] ?: Decision.DENY
        if (decision != Decision.ASK) return decision
        val matches = approval != null && approval.policyVersion == version &&
            approval.expiresAt > now && approval.userId == request.identity.userId &&
            approval.clientId == request.identity.clientId &&
            approval.conversationId == request.conversationId && approval.tool == request.tool &&
            approval.argumentsDigest == request.argumentsDigest
        return if (matches) Decision.ALLOW else Decision.ASK
    }

    @Synchronized
    fun approve(request: ToolRequest, now: Long, lifetime: Long): Approval {
        require(lifetime in 1..300_000) { "Approval lifetime must be 1..300000 ms" }
        check(decide(request, now = now) == Decision.ASK) { "Request cannot be approved" }
        return Approval(request.identity.userId, request.identity.clientId,
            request.conversationId, request.tool, request.argumentsDigest, version,
            Math.addExact(now, lifetime))
    }
}
