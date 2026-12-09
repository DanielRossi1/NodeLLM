package nodellm.gateway

import nodellm.core.*
import java.security.MessageDigest

/** Counters of one run that decide progress: successful tools in order, file changes and code runs, and the final-step rules. */
internal class RunProgress {
    var succeeded = 0
    /** Order of successful tool results; a file change or a successful code run takes the next number. */
    var sequence = 0
    var lastChange = 0
    /** [lastChange] when the last failed call was recorded; a later change ends the failure streak. See [ConversationGuards.failureStreak]. */
    var failureChange = 0
    var lastRun = 0
    /** Digest of the content each project file received from a successful write in this run; any other file change clears it. */
    val fileDigests = mutableMapOf<String, String>()
    /** Project paths whose current text this run created or moved in from such a path: the model's own work, deletable without a prompt. */
    val createdInRun = mutableSetOf<String>()
    /** Steps that ended with a tool call after the tools closed; see [ConversationGuards.STERILE_FINAL_LIMIT]. */
    var sterileFinal = 0
    /** Final-answer corrections spent (action gate and claim check share one budget); see [ConversationFinalGate]. */
    var finalCorrections = 0
    /** Resumes with thinking off after a cut inside the reasoning; see [ConversationReasoningResume]. */
    var reasoningResumes = 0
    var reasoningOff = false
    /** Successful tools of this run with their paths, for the claim check; see [ConversationEvidence]. */
    val done = mutableListOf<DoneAction>()
    /** Successful actions of the earlier runs of this conversation, before [done]; see [RunFacts]. */
    val inherited = mutableListOf<DoneAction>()
    /** Set when the final check asks for a change: the next step is grammar-constrained to one call of these tools (empty = any
     *  offered tool); null when the step is not forced. See [ToolCallGrammar]. */
    var forcedTools: Set<String>? = null
    /** Short reason of the last code run that did not succeed; a later success or file change clears it. Named in the test note. */
    var lastRunError: String? = null
    /** Consecutive calls that ran nothing; any executed call resets it. See [ConversationNoProgress]. */
    var idle = 0
    /** Turns in a row that ended by repeating themselves; a second one fails the run. See [ConversationRepetition]. */
    var repetitions = 0
    /** Plan-without-action re-prompts of this run (one per user turn, see [PlanAnnouncement]). */
    var planReprompts = 0
    /** Warning that tool calls run with a KV cache below F16 (see [KvPrecisionNote]); null when none applies. */
    var kvNote: String? = null
    /** Work only: the last successful result of each identical code run, with [lastChange] when it ran. */
    val codeResults = mutableMapOf<String, Pair<Int, String>>()

    /** Takes over the facts of the earlier runs; a later failure, success or change of this run replaces the inherited error. */
    fun inherit(facts: RunFacts) { inherited += facts.actions; lastRunError = facts.lastRunError }
}

/** Progress rules for tool calls: a write of unchanged content is not progress, and new work resets the repeat counts. */
internal object ConversationProgress {
    val CHANGE_TOOLS = setOf(ProjectWriteTool.NAME, ProjectEditTool.NAME, ProjectMoveTool.NAME, ProjectDeleteTool.NAME)

    fun digest(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Keeps [created] equal to the paths whose text this run made: a new write, and a move carries its source's status along. */
    private fun trackCreated(created: MutableSet<String>, call: ToolCall, metadata: Map<String, Any?>) {
        when (call.name) {
            ProjectWriteTool.NAME -> if (metadata["created"] == true) call.arguments["path"]?.let(created::add)
            ProjectDeleteTool.NAME -> call.arguments["path"]?.let(created::remove)
            ProjectMoveTool.NAME -> {
                val from = call.arguments["path"] ?: return; val to = call.arguments["to"] ?: return
                val owned = from in created
                created.remove(from)
                if (metadata["removedSource"] != true) { created.remove(to); if (owned) created.add(to) }
            }
        }
    }

    /** A write of the content the file already has in this run: nothing runs, and it counts as no progress. */
    fun unchangedWrite(run: ConversationRun, call: ToolCall): Boolean {
        if (call.name != ProjectWriteTool.NAME) return false
        val path = call.arguments["path"] ?: return false
        val content = call.arguments["content"] ?: return false
        return run.progress.fileDigests[path] == digest(content)
    }

    fun unchangedResult(call: ToolCall): String =
        "File unchanged: ${call.arguments["path"]} already has this content. Nothing was written; go on with the next step."

    private fun isCodeRun(name: String): Boolean = name == CodeRunTool.NAME || name in CodeRunTool.LEGACY.keys

    /** Cancelled, denied or expired is not a failure of the code: the note must say so. */
    private fun runFailure(output: String, metadata: Map<String, Any?>): String {
        if (metadata["cancelled"] == true) return "cancelled (denied or expired)"
        val line = output.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }.orEmpty().take(160)
        return "failed: ${line.ifEmpty { "no output" }}"
    }

    /** Records a tool result. A successful file change resets the repeat counts (new work); a successful code run verifies it. */
    fun record(run: ConversationRun, call: ToolCall, failed: Boolean, output: String = "", metadata: Map<String, Any?> = emptyMap()) {
        val progress = run.progress
        if (failed) {
            if (isCodeRun(call.name)) progress.lastRunError = runFailure(output, metadata)
            return
        }
        progress.succeeded++
        val order = ++progress.sequence
        when {
            isCodeRun(call.name) -> {
                progress.lastRun = order
                progress.lastRunError = null
                progress.done += DoneAction(call.name, emptyList(), order, output.takeLast(ConversationEvidence.OUTPUT_TAIL))
            }
            call.name in CHANGE_TOOLS -> {
                progress.done += DoneAction(call.name, ConversationEvidence.paths(call.arguments), order)
                progress.lastChange = order
                progress.lastRunError = null
                run.results.clear()
                progress.fileDigests.clear()
                if (call.name == ProjectWriteTool.NAME) {
                    val path = call.arguments["path"]; val content = call.arguments["content"]
                    if (path != null && content != null) progress.fileDigests[path] = digest(content)
                }
                trackCreated(progress.createdInRun, call, metadata)
            }
        }
    }
}
