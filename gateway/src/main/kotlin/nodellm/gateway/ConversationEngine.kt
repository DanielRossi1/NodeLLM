package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Bounded orchestration workers; all model turns still use the global JobEngine. */
class ConversationEngine(private val jobs: JobEngine, private val tools: ToolBroker,
                         private val authorized: (Identity) -> Boolean,
                         internal val store: ConversationStore = ConversationStore(),
                         private val timeoutMillis: Long = 300_000, private val maximumSteps: Int = 8,
                         /** Whether a Work project still exists for its owner; a deleted project stops its runs. */
                         internal var projectAlive: (Identity, String) -> Boolean = { _, _ -> true },
                         /** Writes one retained snapshot; outside the engine lock, so listing never waits for serialization or fsync. */
                         internal val writer: (String, String, Map<String, Any?>) -> Unit = { user, id, data -> store.save(user, id, data) },
                         /** The built-in tools switched on now; read once per run at submit, and named in the prompt only when mcp.call is offered. */
                         private val builtinHints: () -> List<BuiltinToolHint> = { emptyList() },
                         /** The enabled external MCP server names, read once per run at submit beside the built-in switches. */
                         private val externalHints: () -> List<String> = { emptyList() },
                         /** Keeps the pictures tools produce in the caller's own store; null keeps none. */
                         private val attachments: Attachments? = null) : AutoCloseable {
    internal val lock = Any(); private val writes = Any()
    internal val runs = linkedMapOf<String, ConversationRun>()
    private val workers = Executors.newFixedThreadPool(4) { task -> Thread(task, "nodellm-conversation").apply { isDaemon = true } }
    private var closed = false
    /** Project paths for the owner, or null when unknown; read only by the final claim check. */ internal var projectFiles: (Identity, String) -> Set<String>? = { _, _ -> null }
    private val scheduled = mutableSetOf<String>()
    internal fun outstanding(run: ConversationRun) = !run.terminal() || run.id in scheduled
    /** Runs that only wait for a model do not count: they must not block loading it. */
    fun busy(): Boolean = synchronized(lock) { runs.values.any { outstanding(it) && !it.waitsOnlyForModel() } }
    /** Tool ids this identity may use now (policy and readiness), for server-side automatic tools. */
    /** A tool that works only on a verified Work project: it is refused, or dropped by [ProjectDetachment], without one. */
    fun needsProject(name: String): Boolean = name in ProjectWriteTool.names || "project" in tools.bound(name)
    fun available(identity: Identity): Set<String> = tools.definitions(identity).filter { it["available"] == true }.map { it["id"] as String }.toSet()
    fun toolAllowed(identity: Identity, name: String): Boolean = tools.decision(identity, name) == Decision.ALLOW
    fun decision(identity: Identity, name: String): Decision = tools.decision(identity, name)
    /** The master policy allows skills.create without a prompt (ALLOW): it is then offered in every default chat. */
    fun skillSaveEnabled(identity: Identity): Boolean = DefaultChatTools.skillSaveEnabled(tools.definitions(identity))
    init { require(timeoutMillis in 1..3_600_000 && maximumSteps in 1..ConversationGuards.MAXIMUM_STEPS) }
    internal fun eligible(identity: Identity) = authorized(identity) && identity.scopes.containsAll(setOf("inference:submit", "jobs:read", "jobs:cancel"))
    fun submit(identity: Identity, request: GenerationRequest, names: List<String>, retained: Boolean = true, project: String? = null, chat: String? = null, steps: Int? = null, calls: Int? = null, typedUrls: Set<String> = emptySet(), previous: String? = null, selectedSkills: Set<String>? = null): Map<String, Any?> = synchronized(lock) {
        check(!closed)
        require(names.any { needsProject(it) } == (project != null)) { "Project file tools need exactly one owned Work project" }
        val bindings = listOfNotNull(project?.let { "project" }, chat?.let { "chat" }).toSet()
        require(names.all { name -> tools.bound(name).all { it in bindings } }) { "This tool needs a verified project or chat" }
        if (!eligible(identity)) throw ToolDenied()
        val model = RunModelAdmission.check(jobs, identity, request, names)
        val schemas = ModelToolCatalog.select(tools, identity, names, project != null)
        val master = identity.role == Role.MASTER // Clients can never fill the phone's slots.
        if ((!master && runs.values.count { outstanding(it) && it.identity.role != Role.MASTER } >= 16) ||
            (!master && runs.values.count { outstanding(it) && it.identity.userId == identity.userId } >= 4))
            throw QueueFull("Active conversation limit reached")
        // A run whose terminal state is not on disk stays in memory: evicting it would let the disk show an older state.
        while (runs.size >= 64) runs.remove((runs.entries.firstOrNull { !outstanding(it.value) && it.value.persistenceError == null } ?: throw QueueFull("Conversation journal is full")).key)
        val stepLimit = (steps ?: maximumSteps).coerceIn(1, ConversationGuards.MAXIMUM_STEPS)
        val run = ConversationRun(identity, request.copy(model = model?.id ?: request.model), schemas, stepLimit, timeoutMillis, retained, project, chat,
            (calls ?: ConversationGuards.DEFAULT_CALLS).coerceIn(1, ConversationGuards.MAXIMUM_CALLS), model?.toolProtocol ?: ToolProtocols.MINICPM_XML, typedUrls, ConversationBudget.runTokens(request.parameters.maximumTokens, stepLimit, project != null), previous?.let { facts(identity, it) } ?: RunFacts.EMPTY, selectedSkills)
        run.reasoningPrefilled = ReasoningStart.prefilled(jobs.models, run.request)
        run.builtinTools = builtinHints()
        run.externalServers = externalHints()
        run.event("admitted")
        if (retained) store.admit(identity.userId, run.id, run.view(), runs.values.filter(::outstanding).map { it.id }.toSet())
        runs[run.id] = run
        scheduled += run.id
        workers.execute {
            try { ConversationDriver(jobs, tools, { change -> update(run, change) }, { active(run) }, attachments, { run.project?.let { projectFiles(run.identity, it) } }).run(run) }
            finally { synchronized(lock) { scheduled.remove(run.id) } }
        }
        run.view()
    }
    fun result(identity: Identity, id: String): Any? = synchronized(lock) {
        if (!eligible(identity)) return null
        runs[id]?.takeIf { it.identity.userId == identity.userId }?.shown() ?: store.read(identity.userId, id)
    }
    /**
     * The visible prose of the model turn a live run is generating, for speaking it while it is written (after its reasoning block, cut before any tool-call markup,
     * with a reasoning block that the template pre-opened and has not closed yet counting as no text, see [InterruptedTurn.visible]). [LiveText.turn] names that turn
     * (its job); between two turns it is empty and so is the text. Text is withheld ("") once the run corrects or re-prompts the model ([ConversationRun.correcting]):
     * what such a turn writes is a draft that the final answer may replace. Null when the run is not live.
     */
    fun visibleSoFar(identity: Identity, id: String): LiveText? {
        val (job, prefilled, correcting) = synchronized(lock) { runs[id]?.takeIf { it.identity.userId == identity.userId && eligible(identity) }?.let { Triple(it.activeJob, it.reasoningPrefilled, it.correcting()) } } ?: return null
        if (job == null) return LiveText("", "")
        val text = if (correcting) "" else InterruptedTurn.streamed(jobs, identity, job)?.let { InterruptedTurn.visible(it, prefilled) }.orEmpty()
        return LiveText(job, text)
    }
    /** Reads the journal without the engine lock; live runs are copied under the lock only for the listed ids. */
    fun list(identity: Identity): List<Any> {
        if (!eligible(identity)) throw ToolDenied()
        val stored = store.list(identity.userId)
        val ids = stored.mapTo(mutableSetOf()) { it.get("id").asString }
        val live = synchronized(lock) { runs.values.filter { it.identity.userId == identity.userId && it.id in ids }.associate { run ->
            run.id to run.shown().filterKeys { it !in setOf("events", "transcript", "reasoning", "typedUrls", "facts") } } }
        return stored.map { live[it.get("id").asString] ?: it }
    }
    /** Stops every unfinished run of [userId] before its data is erased; their workers exit on their own. */
    fun stopUser(userId: String) {
        val owned = synchronized(lock) { runs.values.filter { it.identity.userId == userId } }
        owned.filterNot { it.terminal() }.forEach(::cancelRun)
        // Only runs no worker still owns leave memory: a running worker could write after the erase.
        synchronized(lock) { runs.values.removeIf { it.identity.userId == userId && !outstanding(it) } }
    }
    fun busyFor(userId: String): Boolean = synchronized(lock) { runs.values.any { it.identity.userId == userId && outstanding(it) } }
    fun cancel(identity: Identity, id: String): Boolean {
        val run = synchronized(lock) { runs[id]?.takeIf { eligible(identity) && it.identity.userId == identity.userId } } ?: return false
        if (!run.terminal()) cancelRun(run)
        return true
    }
    /** Cancels outside the engine lock: the terminal write happens first, then the job and tool are stopped. */
    private fun cancelRun(run: ConversationRun, reason: String? = null) {
        // The streamed text of the turn in progress is read before the stop: it becomes the answer so far (see [InterruptedTurn]).
        val streaming = synchronized(lock) { run.activeJob }
        val partial = streaming?.let { InterruptedTurn.streamed(jobs, run.identity, it) }
        // The turn may have completed since the read: its text is then already in the transcript and must not be kept again.
        update(run) { state = "CANCELLED"; reason?.let { error = it }; InterruptedTurn.keepStreamed(this, streaming, partial); event("cancelled") }
        val (job, tool) = synchronized(lock) { run.activeJob to run.activeTool }
        job?.let { jobs.cancel(run.identity, it) }; tool?.let { tools.cancel(run.identity, it) }
    }
    /** Captures the state under the lock; the caller writes it with [write]. */
    private fun snapshot(run: ConversationRun): Pair<Long, Map<String, Any?>> { run.revision++; return run.revision to SnapshotBound.bound(run.view()) }
    /** Writes in capture order: a snapshot older than the last one written is skipped, so a late writer cannot roll back. */
    private fun write(run: ConversationRun, captured: Pair<Long, Map<String, Any?>>) {
        if (!run.retained) return
        synchronized(writes) {
            if (captured.first <= run.written) return
            writer(run.identity.userId, run.id, captured.second)
            run.written = captured.first
        }
    }
    private fun persist(run: ConversationRun) = write(run, snapshot(run))
    private fun active(run: ConversationRun): Boolean {
        val live = synchronized(lock) { !closed && !run.terminal() && eligible(run.identity) && System.nanoTime() < run.deadline }
        if (live && ConversationGuards.projectRemoved(run, projectAlive)) { cancelRun(run, ConversationGuards.PROJECT_REMOVED); return false }
        return live
    }
    /** A terminal change stays hidden behind the pre-terminal view until its write has completed; progress is shown at once. */
    private fun update(run: ConversationRun, change: ConversationRun.() -> Unit) {
        val captured = synchronized(lock) {
            if (run.terminal()) return
            val before = run.view()
            run.change()
            if (run.terminal() && run.retained) run.held = before
            snapshot(run)
        }
        try { write(run, captured) } catch (error: Exception) {
            // A terminal state is published even when the disk refuses it: the owner sees the flag, the run never hangs.
            if ((captured.second["state"] as String) !in ConversationRun.terminalStates) throw error
            System.err.println("NodeLLM conversation write failed: ${error.javaClass.name}")
            synchronized(lock) { run.persistenceError = ConversationRun.UNSAVED_RESULT; run.held = null }; return
        }
        synchronized(lock) { if (!run.retained || run.written >= captured.first) run.held = null }
    }
    /** Every unfinished run is interrupted even when its stop cannot be written; the workers always stop. */
    override fun close() {
        try {
            synchronized(lock) {
                runs.values.filter { !it.terminal() }.forEach { run ->
                    try {
                        run.state = "INTERRUPTED"; run.error = "Service stopped: no tools are repeated automatically."
                        run.activeJob?.let { jobs.cancel(run.identity, it) }; run.activeTool?.let { tools.cancel(run.identity, it) }
                        persist(run)
                    } catch (error: Exception) {
                        System.err.println("NodeLLM conversation stop write failed: ${error.javaClass.name}")
                        run.persistenceError = ConversationRun.UNSAVED_RESULT
                    }
                }
            }
        } finally {
            synchronized(lock) { closed = true }
            workers.shutdownNow()
        }
        check(workers.awaitTermination(5, TimeUnit.SECONDS)) { "The orchestrator did not stop" }
    }
}

/** The visible prose written so far by the model turn [turn] of a live run (see [ConversationEngine.visibleSoFar]). */
data class LiveText(val turn: String, val visible: String)
