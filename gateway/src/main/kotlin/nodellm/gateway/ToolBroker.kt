package nodellm.gateway

import nodellm.core.*

/** Bounded tool lane; network/approvals never occupy the model's inference slot. */
class ToolBroker(private val policy: ToolPolicy, private val executor: ToolExecutor,
                 private val authorized: (Identity) -> Boolean,
                 private val clock: () -> Long = System::currentTimeMillis,
                 /** Enables [ProjectWriteTool]: writes go only to the requester's own projects. */
                 private val projects: UserWorkspace? = null,
                 /** Enables [BuiltinSkills.NAME]: read-only node guides offered to the model. */
                 private val skills: BuiltinSkills? = null, private val documents: AttachmentStore? = null,
                 private val nodeTools: List<NodeTool> = emptyList(),
                 approvalWindowMillis: Long = ToolApprovalWindow.DEFAULT_MILLIS) : AutoCloseable {
    private val lock = Any(); internal val window = ToolApprovalWindow.validated(approvalWindowMillis)
    private val runs = linkedMapOf<String, ToolRun>()
    private val lanes = ToolLanes(lock)
    private val runner = ToolRunner(lock, executor, projects, skills, documents, ::nodeTool, ::permitted)
    private var closed = false
    private fun eligible(identity: Identity) = authorized(identity) && "inference:submit" in identity.scopes
    private fun catalog() = executor.definitions() + listOfNotNull(ProjectWriteTool.definition.takeIf { projects != null }, ProjectWriteTool.readDefinition.takeIf { projects != null },
        BuiltinSkills.definition.takeIf { skills != null }, BuiltinSkills.runDefinition.takeIf { skills != null }, DocumentReadTool.definition.takeIf { documents != null }, UserQuestion.definition, CsvTool.definition) + nodeTools.map { it.definition }
    private fun nodeTool(name: String) = nodeTools.find { it.definition.id == name }
    fun schema(name: String) = nodeTool(name)?.schema
    fun bound(name: String) = nodeTool(name)?.bound ?: if (name in ProjectWriteTool.names) setOf("project") else emptySet()
    /** Includes approval/input waits and cancelled workers until their actual return. No owner data. */
    fun busy(): Boolean = synchronized(lock) { sweep(); runs.values.any { it.outstanding() } }
    fun definitions(identity: Identity): List<Map<String, Any>> = clock().let { now -> catalog().map { tool ->
        val decision = if (eligible(identity)) policy.decide(ToolRun(identity, tool.id, emptyMap(), now).request, now = now) else Decision.DENY
        mapOf("id" to tool.id, "label" to tool.label, "ready" to tool.ready, "policy" to decision.name,
            "available" to (tool.ready && decision != Decision.DENY), "reason" to if (!tool.ready) tool.reason else if (decision == Decision.DENY) "Denied by master" else if (decision == Decision.ASK) "Requires approval on the phone" else "Available")
    } }
    fun decision(identity: Identity, name: String): Decision = clock().let { now ->
        if (eligible(identity)) policy.decide(ToolRun(identity, name, emptyMap(), now).request, now = now) else Decision.DENY }
    fun submit(identity: Identity, tool: String, arguments: Map<String, String>, mode: String = "policy",
               trusted: Set<String> = emptySet(), selectedSkills: Set<String>? = null): Map<String, Any?> = synchronized(lock) {
        check(!closed)
        if (!eligible(identity)) throw ToolDenied()
        val definition = catalog().find { it.id == tool } ?: throw ToolArgumentError("Unknown tool: $tool.")
        if (!definition.ready) throw ToolUnavailable(definition.reason)
        val accepted = CodeRunSource.reconciled(tool, projects, identity, arguments)
        try { nodeTool(tool)?.validate(accepted) ?: ToolArguments.validate(tool, accepted) }
        catch (error: com.google.gson.JsonParseException) {
            throw ToolArgumentError("Tool arguments contain malformed JSON.")
        } catch (error: ToolArgumentError) { throw error }
        catch (error: IllegalArgumentException) {
            // A validator that refused without its own text (a bare require) still tells the caller which tool and what to check.
            val text = error.message?.takeIf { it.isNotBlank() && it != "Failed requirement." }
            throw ToolArgumentError(text ?: "Invalid arguments for $tool. Check the argument names, values and limits in the tool description.")
        }
        sweep()
        // The phone master is outside the shared client cap but keeps its own per-identity cap.
        if ((identity.role != Role.MASTER && runs.values.count { it.outstanding() && it.identity.role != Role.MASTER } >= 16) ||
            runs.values.count { it.outstanding() && it.identity.clientId == identity.clientId } >= 4)
            throw QueueFull("Tool execution limit reached")
        while (runs.size >= 64) {
            val oldest = runs.entries.firstOrNull { !it.value.outstanding() } ?: throw QueueFull("Tool journal is full")
            runs.remove(oldest.key)
        }
        val inlined = CodeRunSource.inline(tool, projects, identity, accepted)
        val run = ToolRun(identity, tool, ProjectBase.bound(projects, identity, tool, accepted), clock(), mode, trusted, bound = bound(tool) + ProjectBase.boundNames(tool), selectedSkills = selectedSkills).also { it.readOnly = nodeTool(tool)?.readOnly == true; it.sourceDigest = CodeRunSource.digest(tool, accepted, inlined) }
        ToolConsent.admit(run, policy, clock(), ::autoApproved, ::sensitive)
        runs[run.id] = run
        if (run.state == "QUEUED") { if(tool==UserQuestion.NAME)run.state="WAITING_INPUT" else schedule(run) }
        run.view()
    }
    fun answer(identity: Identity,id: String,text: String): Map<String,Any?>? = synchronized(lock) {
        val run=runs[id]?.takeIf { eligible(identity) && it.identity.userId==identity.userId } ?: return null
        UserQuestion.answer(text)
        check(run.tool==UserQuestion.NAME && run.state=="WAITING_INPUT" && permitted(run)) { "This question is no longer awaiting an answer" }
        run.result=ToolExecution(text,metadata=mapOf("userProvided" to true,"grantsPermissions" to false));run.state="COMPLETED";run.view()
    }
    fun result(identity: Identity, id: String): Map<String, Any?>? = synchronized(lock) {
        sweep()
        runs[id]?.takeIf { eligible(identity) && it.identity.userId == identity.userId }?.view()
    }
    /** Drops the pictures of a finished run once the caller has stored them: the result stays listed, the pixels do not stay in memory. */
    fun releaseImages(identity: Identity, id: String): Unit = synchronized(lock) {
        runs[id]?.takeIf { eligible(identity) && it.identity.userId == identity.userId }?.let { run -> run.result = run.result?.copy(images = emptyList()) }
    }
    fun cancel(identity: Identity, id: String): Boolean = synchronized(lock) {
        val run = runs[id]?.takeIf { eligible(identity) && it.identity.userId == identity.userId } ?: return false
        if (!run.terminal()) run.state = "CANCELLED"
        true
    }
    fun pending(actor: Identity, channel: Channel): List<Map<String, Any?>> = synchronized(lock) {
        check(Access.mayAdminister(actor, channel))
        sweep()
        runs.values.filter { it.state == "WAITING_APPROVAL" }.map { it.view() }
    }
    fun approve(actor: Identity, channel: Channel, id: String, allow: Boolean): Map<String, Any?> = synchronized(lock) {
        check(!closed)
        check(Access.mayAdminister(actor, channel))
        val run = runs[id] ?: throw IllegalArgumentException("Unknown approval")
        require(run.state == "WAITING_APPROVAL") { "Approval already consumed" }
        if (!allow || !authorized(run.identity) || ToolApprovalWindow.expired(run, clock(), window)) ToolApprovalWindow.cancel(run, ToolApprovalWindow.reason(allow, authorized(run.identity)), window)
        else {
            ToolConsent.approve(run, policy, clock())
            run.state = if(run.tool==UserQuestion.NAME)"WAITING_INPUT" else "QUEUED"; if(run.state=="QUEUED")schedule(run)
        }
        run.view()
    }
    /** Revoked or expired requesters lose their pending runs even if they can no longer cancel them. */
    private fun sweep() = runs.values.filter { !it.terminal() }
        .filter { !authorized(it.identity) || ToolApprovalWindow.expired(it, clock(), window) }.forEach { ToolApprovalWindow.cancel(it, if (!authorized(it.identity)) ToolApprovalWindow.REVOKED else ToolApprovalWindow.EXPIRED, window) }
    private fun permitted(run: ToolRun): Boolean = synchronized(lock) {
        !closed && !run.terminal() && authorized(run.identity) && !ToolApprovalWindow.expired(run, clock(), window) && ToolConsent.permits(run, policy, clock(), ::autoApproved, ::sensitive)
    }
    /** The master's run-without-asking marks for this call; a tool that offers no such mark is never covered. */
    private fun autoApproved(run: ToolRun): Boolean = (nodeTool(run.tool) as? AutoApprovable)?.autoApproves(run.arguments) == true
    /** A call to a sensitive built-in: nothing but the master's approval of that call lets it run (see [ToolConsent]). */
    private fun sensitive(run: ToolRun): Boolean = (nodeTool(run.tool) as? AutoApprovable)?.isSensitive(run.arguments) == true
    /** One lane task per admitted run; local tools and network-bound tools never share a worker (see [ToolLane]). */
    private fun schedule(admitted: ToolRun) {
        admitted.scheduled = true
        lanes.submit(admitted) { runner.run(it) }
    }
    override fun close() { synchronized(lock) { closed = true }; lanes.close() }
}
