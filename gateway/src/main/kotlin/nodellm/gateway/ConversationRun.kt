package nodellm.gateway

import nodellm.core.*
import java.time.ZonedDateTime
import java.util.UUID

internal class ConversationRun(val identity: Identity, val request: GenerationRequest,
                               var schemas: List<ModelTool>, val maximumSteps: Int, val timeoutMillis: Long, val retained: Boolean = true,
                               /** Owner-verified Work project bound by the server; the model can never choose it. */
                               val project: String? = null,
                               /** Owner-verified chat whose archive search tools read; bound by the server. */
                               val chat: String? = null,
                               /** Tool calls allowed in this run (larger in deep research mode). */
                               val maximumCalls: Int = 6,
                               /** Tool protocol of the loaded model's template, chosen by the node, never by the request. */
                               var protocol: String? = nodellm.core.ToolProtocols.MINICPM_XML,
                               /** Normalized URLs the user typed across this run, before attachment text: the only typed fetch sources. */
                               val typedUrls: Set<String> = emptySet(),
                               /** Total output tokens of the run when it exceeds one reply (Work); null keeps a single reply budget. */
                               val outputBudget: Int? = null,
                               /** Facts of the earlier runs of this conversation; the claim check judges this run's answer against them. */
                               inherited: RunFacts = RunFacts.EMPTY,
                               /** Skills the chat selected for this turn; null when no selection applies. Checked again at each skills.read. */
                               val selectedSkills: Set<String>? = null) {
    val bindings: Map<String, String> get() = listOfNotNull(project?.let { "project" to it }, chat?.let { "chat" to it }).toMap()
    val id = UUID.randomUUID().toString()
    val createdAt = System.currentTimeMillis()
    /** Node clock of this run: the date and time note of every step, so steps 2..N keep the prompt bytes of step 1. */
    val nodeClock: ZonedDateTime = ZonedDateTime.now()
    /** Unlimited while a master run waits for its model; the full budget starts when the model is ready. */
    var deadline = System.nanoTime() + timeoutMillis * 1_000_000
    /** Budget left while the run waits for a person (approval or question); null while the deadline runs. */
    private var pausedRemaining: Long? = null
    /** A person's answer time is not the run's budget: the deadline stops and resumes with the remaining time. Call under the engine lock. */
    fun pauseForPerson() { if (pausedRemaining == null && deadline != Long.MAX_VALUE) { pausedRemaining = maxOf(0L, deadline - System.nanoTime()); deadline = Long.MAX_VALUE } }
    fun resumeAfterPerson() { pausedRemaining?.let { deadline = System.nanoTime() + it; pausedRemaining = null } }
    val transcript = request.messages.toMutableList()
    /** Size class of the run's first turn: every later step of the run keeps it, even when injected messages end with a user role. */
    val turnWeight: TurnWeight = TurnComplexity.weigh(request.messages, request.parameters)
    val events = mutableListOf<Map<String, Any?>>()
    val duplicateCalls = mutableSetOf<String>()
    val results = mutableMapOf<String, Int>()
    /** Progress counters of this run: successful tools, file changes and code runs in order, and the final-step rules. */
    val progress = RunProgress().also { it.inherit(inherited) }
    var state = "QUEUED"
    /** Set when a stop kept the text of the turn in progress as this run's answer (see [InterruptedTurn]). */
    var interrupted = false
    var output = ""
    /** Reasoning of each model turn, in order; for display only. */
    val reasoning = mutableListOf<String>()
    var error: String? = null
    /** Advances with every captured change (engine lock); [written] is the last revision saved (engine write monitor). */
    var revision = 0L
    var written = 0L
    var activeJob: String? = null
    var activeTool: String? = null
    var completionTokens = 0
    /** Work answer text cut by the step limit, joined with the final step's text; see [ConversationPresentation.continued]. */
    var partialAnswer = ""
    var continuations = 0
    /** Output tokens of the whole run; each model step is capped by [stepTokens] within it. */
    val runTokens: Int = outputBudget ?: request.parameters.maximumTokens
    fun remainingTokens(): Int = runTokens - completionTokens
    /** Output tokens of the next model turn: one reply (a Work step is capped by [ConversationBudget.stepReply]), or less when the run has less left. */
    fun stepTokens(contextSize: Int?): Int =
        minOf(if (outputBudget == null) request.parameters.maximumTokens else ConversationBudget.stepReply(request.parameters.maximumTokens, contextSize),
            remainingTokens().let { left -> heldBack().let { if (left > it) left - it else left } })
    /** Output a chat run keeps for a reasoning resume (see [ConversationBudget.answerReserve]); a Work run budgets per step and keeps none. */
    val answerReserve: Int = if (outputBudget == null) ConversationBudget.answerReserve(runTokens) else 0
    /** The reserve still held back from the next step: until a resume has switched thinking off, while one more step may still run after it. */
    private fun heldBack(): Int =
        if (progress.reasoningOff || progress.reasoningResumes >= ConversationReasoningResume.ATTEMPTS || steps + 2 >= maximumSteps) 0 else answerReserve
    /** A run with more than one reply of output reserves room for a complete tool call in every tool-enabled step. */
    fun reservesToolCall(): Boolean = outputBudget != null
    var promptTokens = 0
    /** Prompts rendered with the marker-neutralizing fallback during this run (diagnostic). */
    var promptFallbacks = 0
    var contextWindow: ContextWindow? = null
    var finishReason: FinishReason? = null
    var steps = 0
    /** Last refused tool calls with their precise reason and raw excerpt; shown to the master only (see [view]). */
    val parseFailures = ArrayDeque<ToolParseDiagnostic>()
    fun recordParseFailure(diagnostic: ToolParseDiagnostic) { parseFailures.addLast(diagnostic); if (parseFailures.size > 3) parseFailures.removeFirst() }
    /** Measured cost of each model turn, in order: prefill, decode, reused prompt tokens and reasoning (diagnostic only). */
    val turnTimings = mutableListOf<Map<String, Any?>>()
    fun recordTurn(outcome: GenerationOutcome, spent: Int) {
        turnTimings += mapOf("step" to steps, "promptTokens" to outcome.promptTokens, "completionTokens" to spent,
            "finishReason" to outcome.reason.name) + (outcome.timings?.view() ?: emptyMap())
    }
    /** Sums over all turns when the runtime reported timings; absent otherwise (never estimated). */
    fun timingTotals(): Map<String, Int>? = turnTimings.takeIf { turns -> turns.any { it.containsKey("prefillMs") } }?.let { turns ->
        listOf("prefillMs", "decodeMs", "reasoningTokens", "reusedTokens", "majorFaults", "prefillMajorFaults", "decodeMajorFaults", "promptTokens", "completionTokens").associateWith { key -> turns.sumOf { (it[key] as? Int) ?: 0 } } + ("turns" to turns.size)
    }
    var calls = 0
    /** Last executed call that failed, with its consecutive count; see [ConversationGuards.failureStreak]. */
    var lastFailure: Pair<String, Int>? = null
    /** Earliest nanoTime of the next check that the Work project still exists. */
    var nextProjectCheck = 0L
    /** Consecutive tool attempts refused before execution (malformed, unknown or rejected arguments). Reset by a tool that ran and
     *  succeeded; the run fails when a fourth refusal comes in a row (see [MAX_ARGUMENT_CORRECTIONS]). */
    var argumentCorrections = 0
    /** One clarification per user request; an answer must lead to work, not another question. */
    var questionsAsked = 0
    var questionReply = ""
    /** Guide reads admitted in this run; capped by [SkillReadBudget]. */
    var skillReads = 0
    var responseCorrections = 0
    /**
     * True once the run re-prompts the model (a format or final-answer correction, a plan re-prompt, a reasoning resume): from then on the text a turn writes is a draft that
     * may be replaced, so it is not spoken while it is written (see [ConversationEngine.visibleSoFar]).
     */
    fun correcting(): Boolean = responseCorrections > 0 || progress.finalCorrections > 0 || progress.planReprompts > 0 || progress.reasoningResumes > 0
    /** No further tool calls in this run (repeated results); the next step must answer with what was found. */
    var toolsClosed = false
    /** The master's run is queued until a model that matches it is loaded (same notice as /api/jobs). */
    var waitingForModel = false
    /** Reasoning block opened by the template for the turns of this run (see [ReasoningStart]); set once at submission. */
    var reasoningPrefilled = false
    /** Built-in tools switched on when the run was admitted; the step names them only while mcp.call is offered (see [ConversationParameters]). */
    var builtinTools: List<BuiltinToolHint> = emptyList()
    /** Enabled external MCP server names read at admission; the step names them only while mcp.tools and mcp.call are offered. */
    var externalServers: List<String> = emptyList()
    var modelLoading = false
    /** Calls the master denied in this run, keyed by [ConversationDenials.key]; a repeat gets the same refusal text. */
    val deniedCalls = mutableMapOf<String, String>()
    /** One-line note for the owner, such as tools unavailable on the loaded model. */
    var notice: String? = null
    fun terminal() = state in terminalStates
    /** A master run that only waits for its model: no model turn, tool or question is in progress, so it blocks no model change. */
    fun waitsOnlyForModel(): Boolean = waitingForModel && activeJob == null && activeTool == null
    /** Pre-terminal view shown to clients until the terminal write is durable; null when the live view is shown. */
    var held: Map<String, Any?>? = null
    /** Set when the terminal state could not be written; the state is then published without waiting for the disk. */
    var persistenceError: String? = null
    fun shown(): Map<String, Any?> = held ?: view()
    fun shownState(): String = held?.get("state") as String? ?: state
    @Suppress("UNCHECKED_CAST") fun shownTranscript(): List<ChatMessage> = held?.get("transcript") as List<ChatMessage>? ?: transcript.toList()
    private var sequence = 0
    /** Keep 64 events, preferring tool boundaries over progress. The first admission and newest event survive overflow.
     *  Removing progress preserves all tool boundaries within the existing 12-call budget; persistence may still fail. */
    fun event(type: String, data: Map<String, Any?> = emptyMap()) {
        if (events.size >= 64) {
            val oldest = events.indexOfFirst { it["type"] in setOf("tool_state", "generation_start") }.takeIf { it >= 0 } ?: 1
            events.removeAt(oldest)
        }
        events += mapOf("seq" to ++sequence, "type" to type, "createdAt" to System.currentTimeMillis(), "data" to data)
    }
    fun view(): Map<String, Any?> = mapOf("id" to id, "state" to state, "output" to output, "error" to error,
        "createdAt" to createdAt, "userId" to identity.userId, "clientId" to identity.clientId,
        "model" to request.model, "tools" to schemas.map { it.name }, "transcript" to transcript.toList(), "reasoning" to reasoning.toList(),
        "waitingForModel" to waitingForModel, "modelLoading" to modelLoading, "notice" to notice,
        "activeJob" to activeJob, "activeTool" to activeTool, "events" to events.toList(),
        "completionTokens" to completionTokens, "promptTokens" to promptTokens, "promptFallbacks" to promptFallbacks, "steps" to steps, "calls" to calls,
        "turnTimings" to turnTimings.toList(), "timings" to timingTotals(), "contextWindow" to contextWindow,"finishReason" to finishReason,"maximumTokens" to request.parameters.maximumTokens, "maximumSteps" to maximumSteps, "timeoutMillis" to timeoutMillis,
        "typedUrls" to typedUrls.sorted(), "reasoningPrefilled" to reasoningPrefilled, "facts" to RunFacts.of(progress).toJson()) + (chat?.let { mapOf("chat" to it) } ?: emptyMap()) + (project?.let { mapOf("project" to it) } ?: emptyMap()) + (persistenceError?.let { mapOf("persistenceError" to it) } ?: emptyMap()) + (progress.kvNote?.let { mapOf("kvNote" to it) } ?: emptyMap()) + (if (interrupted) mapOf("interrupted" to true) else emptyMap()) +
        (if (identity.role == Role.MASTER && parseFailures.isNotEmpty()) mapOf("toolDiagnostics" to parseFailures.map { it.view() }) else emptyMap())
    companion object {
        val terminalStates = setOf("COMPLETED", "FAILED", "CANCELLED", "INTERRUPTED")
        /** Shown to the owner when a terminal state could not be written: the result is in memory only. */
        const val UNSAVED_RESULT = "Result not saved to disk"
        /** Consecutive refused tool attempts a run may correct before it fails. */
        const val MAX_ARGUMENT_CORRECTIONS = 3
    }
}
