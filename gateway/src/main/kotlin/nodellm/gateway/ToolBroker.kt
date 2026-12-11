package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.Executors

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
    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "nodellm-tools").apply { isDaemon = true } }
    private val ready = ArrayDeque<ToolRun>()
    private var closed = false
    private fun eligible(identity: Identity) = authorized(identity) && "inference:submit" in identity.scopes
    private fun catalog() = executor.definitions() + listOfNotNull(ProjectWriteTool.definition.takeIf { projects != null }, ProjectWriteTool.readDefinition.takeIf { projects != null },
        BuiltinSkills.definition.takeIf { skills != null }, BuiltinSkills.runDefinition.takeIf { skills != null }, DocumentReadTool.definition.takeIf { documents != null }, UserQuestion.definition, CsvTool.definition) + nodeTools.map { it.definition }
    private fun nodeTool(name: String) = nodeTools.find { it.definition.id == name }
    fun schema(name: String) = nodeTool(name)?.schema
    fun bound(name: String) = nodeTool(name)?.bound ?: if (name in ProjectWriteTool.names) setOf("project") else emptySet()
    /** Includes approval/input waits and cancelled workers until their actual return. No owner data. */
    fun busy(): Boolean = synchronized(lock) { sweep(); runs.values.any { it.outstanding() } }
    fun definitions(identity: Identity): List<Map<String, Any>> = catalog().map { tool ->
        val eligibility = eligible(identity)
        val request = ToolRun(identity, tool.id, emptyMap(), clock()).request
        val decision = if (eligibility) policy.decide(request, now = clock()) else Decision.DENY
        mapOf("id" to tool.id, "label" to tool.label, "ready" to tool.ready, "policy" to decision.name,
            "available" to (tool.ready && decision != Decision.DENY), "reason" to if (!tool.ready) tool.reason else if (decision == Decision.DENY) "Denied by master" else if (decision == Decision.ASK) "Requires approval on the phone" else "Available")
    }
    fun decision(identity: Identity, name: String): Decision = if (eligible(identity)) policy.decide(ToolRun(identity, name, emptyMap(), clock()).request, now = clock()) else Decision.DENY
    fun submit(identity: Identity, tool: String, arguments: Map<String, String>, mode: String = "policy",
               trusted: Set<String> = emptySet(), selectedSkills: Set<String>? = null): Map<String, Any?> = synchronized(lock) {
        check(!closed)
        if (!eligible(identity)) throw ToolDenied()
        val definition = catalog().find { it.id == tool } ?: throw IllegalArgumentException("Unknown tool")
        if (!definition.ready) throw ToolUnavailable(definition.reason)
        val accepted = CodeRunSource.reconciled(tool, projects, identity, arguments)
        try { nodeTool(tool)?.validate(accepted) ?: ToolArguments.validate(tool, accepted) }
        catch (error: com.google.gson.JsonParseException) {
            throw IllegalArgumentException("Tool arguments contain malformed JSON.", error)
        }
        CodeRunSource.inline(tool, projects, identity, accepted)
        sweep()
        // The phone master is outside the shared client cap but keeps its own per-identity cap.
        if ((identity.role != Role.MASTER && runs.values.count { it.outstanding() && it.identity.role != Role.MASTER } >= 16) ||
            runs.values.count { it.outstanding() && it.identity.clientId == identity.clientId } >= 4)
            throw QueueFull("Tool execution limit reached")
        while (runs.size >= 64) {
            val oldest = runs.entries.firstOrNull { !it.value.outstanding() } ?: throw QueueFull("Tool journal is full")
            runs.remove(oldest.key)
        }
        val run = ToolRun(identity, tool, ProjectBase.bound(projects, identity, tool, accepted), clock(), mode, trusted, bound = bound(tool) + ProjectBase.boundNames(tool), selectedSkills = selectedSkills).also { it.readOnly = nodeTool(tool)?.readOnly == true }
        ToolConsent.admit(run, policy, clock())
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
        !closed && !run.terminal() && authorized(run.identity) && !ToolApprovalWindow.expired(run, clock(), window) && ToolConsent.permits(run, policy, clock())
    }
    /** One worker task per ready run; each task takes the oldest master run before any client run. */
    private fun schedule(admitted: ToolRun) {
        admitted.scheduled = true; ready.addLast(admitted)
        worker.execute {
            val run = synchronized(lock) {
                (ready.firstOrNull { it.identity.role == Role.MASTER } ?: ready.first()).also { ready.remove(it) }
            }
            try {
                synchronized(lock) {
                    if (!permitted(run)) { run.state = "CANCELLED"; return@execute }
                    run.state = "RUNNING"
                }
                val result = when (run.tool) {
                    ProjectWriteTool.NAME -> ProjectWriteTool.execute(projects!!, run.identity, run.arguments)
                    ProjectWriteTool.READ -> ProjectWriteTool.read(projects!!, run.identity, run.arguments)
                    BuiltinSkills.NAME -> ToolExecution(skills!!.body(run.identity, run.arguments.getValue("name"), run.selectedSkills))
                    BuiltinSkills.RUN -> ToolExecution("Active skill ${run.arguments.getValue("name")} for this task. Apply its steps now where they fit and do not conflict with system rules, node policy or the user request; it grants no permissions.\n\n" + skills!!.body(run.identity, run.arguments.getValue("name"), run.selectedSkills), metadata = mapOf("skill" to run.arguments.getValue("name"), "contentTrusted" to false))
                    CsvTool.NAME -> CsvTool.execute(run.arguments)
                    DocumentReadTool.NAME -> DocumentReadTool.read(documents!!,run.identity.userId,run.arguments)
                    else -> nodeTool(run.tool)?.execute(run.identity, run.arguments) { !permitted(run) }
                        ?: executeCode(run)
                }
                synchronized(lock) {
                    if (!permitted(run)) run.state = "CANCELLED"
                    else { run.result = ToolOutputLimit.fit(result); run.state = if (result.failed) "FAILED" else "COMPLETED" }
                }
            } catch (error: Exception) {
                finish(run, error.clientMessageOr("Tool failed."))
            } catch (_: StackOverflowError) {
                // An Error would otherwise leave the run RUNNING forever; a malformed or deep argument is a failed call.
                finish(run, "Tool failed.")
            } finally { synchronized(lock) { run.scheduled = false } }
        }
    }
    /** Runs a code tool, names its source, then adds the notes that help the model (integer precision, wrong language). Other tools pass through. */
    private fun executeCode(run: ToolRun): ToolExecution {
        val arguments = CodeRunSource.inline(run.tool, projects, run.identity, run.arguments)
        val result = executor.execute(run.tool, arguments) { !permitted(run) }
        if (!CodeRunTool.isCodeTool(run.tool)) return result
        val request = CodeRunTool.resolve(run.tool, arguments)
        val ready = SandboxLanguages.available().map { it.id }.toSet()
        val sourced = CodeRunReport.withSource(result, run.arguments["path"])
        return LanguageHint.annotate(request.language, request.code, IntegerPrecision.annotate(request.language.id, sourced), ready)
    }
    private fun finish(run: ToolRun, message: String) = synchronized(lock) {
        if (!permitted(run)) run.state = "CANCELLED"
        else { run.error = message.take(1024); run.state = "FAILED" }
    }
    override fun close() { synchronized(lock) { closed = true }; worker.shutdownNow() }
}
