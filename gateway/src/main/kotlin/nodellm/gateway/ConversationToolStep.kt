package nodellm.gateway

import nodellm.core.*

/** Runs the calls of one model turn: admission, the arguments the server binds, the execution and the result the model reads. */
internal class ConversationToolStep(private val tools: ToolBroker, private val update: (ConversationRun.() -> Unit) -> Unit,
                                    private val active: () -> Boolean, attachments: Attachments? = null) {
    private val pictures = ToolImageStep(attachments)
    /** Adds the pictures the turn's tools produced, as untrusted user-role messages after all its tool results. */
    fun endBatch() { val messages = pictures.take(); if (messages.isNotEmpty()) update { transcript += messages } }
    /** Tool id of the call in progress; the driver cancels it when the run stops. */
    var currentTool: String? = null
    private val batch = ConversationBatch()
    /** Keys of the calls already admitted in the current model turn; an identical one is not run twice. */
    private val turnKeys = mutableSetOf<String>()
    /** Starts one model turn's batch: destructive changes are counted per turn. */
    fun beginBatch() { batch.begin(); turnKeys.clear() }
    private fun checkActive() { requireRun(active()) { "Conversation cancelled or expired, or credential revoked." } }

    /** A call that does not run still gets a result, so the transcript keeps every call and says why it did not run. */
    fun skip(call: ToolCall, reason: String) {
        checkActive()
        update { transcript += ChatMessage("tool", "Not executed: $reason. Answer with the results already obtained.", call.id, call.name)
            event("tool_rejected", mapOf("callId" to call.id, "tool" to call.name, "reason" to "Not executed: $reason")) }
    }

    /** A destructive change already ran on [path] in this turn: the call waits until the model has read the result. */
    private fun skipChanged(call: ToolCall, path: String) {
        checkActive()
        update { transcript += ChatMessage("tool", "Skipped: $path already changed in this step; check the result first.", call.id, call.name)
            event("tool_rejected", mapOf("callId" to call.id, "tool" to call.name, "reason" to "Skipped: path already changed in this step")) }
    }

    fun execute(run: ConversationRun, requested: ToolCall, notes: List<String> = emptyList()) {
        checkActive()
        val call = McpCallTool.completed(requested)
        if (call.name == UserQuestion.NAME && run.questionsAsked > 0) {
            update { ConversationNoProgress.idle(this); transcript += ChatMessage("tool", ArgumentCorrection.invalid(call, "One clarification was already requested. " + UserQuestion.followUp(run.questionReply)), call.id, call.name)
                event("tool_rejected", mapOf("tool" to call.name, "reason" to "Clarification limit; no second question")) }
            return
        }
        // Regression: the model called "bash" and the run ended with "The master denied this tool". Nothing runs; it learns the real tools.
        val schema = run.schemas.find { it.name == call.name } ?: run {
            requireRun(run.argumentCorrections < ConversationRun.MAX_ARGUMENT_CORRECTIONS) { "The model kept calling tools that are not available here (${call.name.take(64)}); nothing was executed." }
            ToolCallDiagnostics.argumentsRejected(call.name, call.arguments, "unknown tool name")
            update { argumentCorrections++; ConversationNoProgress.idle(this); transcript += ChatMessage("tool", ArgumentCorrection.unknown(call, run.schemas.map { it.name }), call.id, call.name)
                event("tool_rejected", mapOf("callId" to call.id, "tool" to call.name.take(64), "reason" to "Unknown tool; no execution")) }
            return
        }
        if (SkillReadBudget.exhausted(run, call.name)) { update { SkillReadBudget.refuse(this, call) }; return }
        val key = CallKey.of(call.name, call.arguments)
        // Same model turn, identical call: not run again, not progress and not a failure, in chat and Work alike. Chat still closes
        // its tools on a repeat, as it always has; Work keeps them open because its files may have changed since.
        if (!turnKeys.add(key)) {
            update { if (project == null) toolsClosed = true; ConversationNoProgress.idle(this); transcript += ChatMessage("tool", ConversationGuards.DUPLICATE_IN_STEP, call.id, call.name)
                event("tool_rejected", mapOf("callId" to call.id, "tool" to call.name, "reason" to "Duplicate in this step; no execution")) }
            return
        }
        // A call identical to one the master denied earlier in this run gets that refusal again, never a new approval request.
        run.deniedCalls[key]?.let { refusal ->
            update { ConversationNoProgress.idle(this); transcript += ChatMessage("tool", ConversationDenials.result(call, refusal), call.id, call.name)
                event("tool_rejected", mapOf("callId" to call.id, "tool" to call.name, "reason" to "Denied earlier in this run; not submitted again")) }
            return
        }
        // A repeated identical call runs nothing again: the model is told, tools close and the next step answers.
        if (ConversationGuards.refuses(run, key)) {
            update { toolsClosed = true; ConversationNoProgress.idle(this); transcript += ChatMessage("tool", ArgumentCorrection.repeated(call), call.id, call.name)
                event("tool_rejected", mapOf("callId" to call.id, "tool" to call.name, "reason" to "Repeated call; no execution")) }
            return
        }
        if (!schema.accepts(call.arguments)) {
            ToolCallDiagnostics.argumentsRejected(call.name, call.arguments, "arguments do not match the tool schema")
            val message = ArgumentCorrection.message(schema, call, ToolCallInstructions.correctionExample(run.protocol, call.name, run.schemas))
            // Missing fields get one correction; a value of the wrong type gets the same budget as any refused argument.
            ConversationGuards.release(run, key)
            val mistyped = ArgumentCorrection.missing(schema, call).isEmpty()
            requireRun(run.argumentCorrections < if (mistyped) ConversationRun.MAX_ARGUMENT_CORRECTIONS else 1) {
                if (mistyped) "The model kept sending invalid tool arguments; no tool was executed." else "Required tool arguments are still missing; no tool was executed." }
            update {
                argumentCorrections++; ConversationNoProgress.idle(this)
                transcript += ChatMessage("tool", message, call.id, call.name)
                event("tool_rejected", mapOf("callId" to call.id, "tool" to call.name, "reason" to "Missing required arguments; no execution"))
            }
            return
        }
        // Work only: an identical code run with no file change since its last success is answered, not run again.
        ConversationNoProgress.repeatedRun(run, key)?.let { previous ->
            ConversationGuards.release(run, key)
            update { ConversationNoProgress.idle(this); transcript += ChatMessage("tool", previous, call.id, call.name)
                event("tool_rejected", mapOf("callId" to call.id, "tool" to call.name, "reason" to "Identical run without file changes; no execution")) }
            return
        }
        // Progress: a write of the content the file already has is answered without running, and it is not progress.
        if (ConversationProgress.unchangedWrite(run, call)) {
            ConversationGuards.release(run, key)
            update { ConversationNoProgress.idle(this); transcript += ChatMessage("tool", ConversationProgress.unchangedResult(call), call.id, call.name)
                event("tool_rejected", mapOf("callId" to call.id, "tool" to call.name, "reason" to "File unchanged; no execution")) }
            return
        }
        batch.blockedBy(call)?.let { path -> ConversationGuards.release(run, key); skipChanged(call, path); return }
        // Server-bound arguments (project, chat) come from the verified request, never from the model's call.
        // A code run names a project file only in a project conversation: the project is bound here, and a model-given project is dropped.
        val codeRun = CodeRunTool.isCodeTool(call.name)
        val projectFile = if (codeRun && "path" in call.arguments) run.bindings["project"]?.let { mapOf("project" to it) } ?: emptyMap() else emptyMap()
        val arguments = ToolArgumentAliases.normalize(call.name, (if (codeRun) call.arguments - "project" else call.arguments) + projectFile +
            tools.bound(call.name).associateWith { key -> run.bindings[key] ?: throw ToolDenied() })
        val mode = DestructiveCalls.approvalMode(call, run.progress.createdInRun, run.request.parameters.approvalMode)
        val admitted = try { tools.submit(run.identity, call.name, arguments, mode, FetchProvenance.trusted(run.typedUrls, run.transcript), run.selectedSkills) } catch (_: QueueFull) {
            // A full tool lane is a refusal the model can read, not a failed run: the call is skipped with its reason.
            ConversationGuards.release(run, key)
            skip(call, "the tool queue is full right now"); return
        } catch (error: IllegalArgumentException) {
            if (error is UsageLimit || error is ContextBudgetExceeded) throw error
            ConversationGuards.release(run, key)
            // Regression: documents.read with id "1" ended the whole run with "Invalid UUID string: 1".
            requireRun(run.argumentCorrections < ConversationRun.MAX_ARGUMENT_CORRECTIONS) { "The model kept sending invalid tool arguments; no tool was executed." }
            ToolCallDiagnostics.argumentsRejected(call.name, call.arguments, error.message ?: "invalid arguments")
            update { argumentCorrections++; ConversationNoProgress.idle(this); transcript += ChatMessage("tool", ArgumentCorrection.invalid(call, error.message ?: "invalid arguments", ToolCallInstructions.correctionExample(run.protocol, call.name, run.schemas)), call.id, call.name)
                event("tool_rejected", mapOf("callId" to call.id, "tool" to call.name, "reason" to "Invalid arguments; no execution")) }
            return
        }
        val id = admitted["id"] as String
        if (call.name == UserQuestion.NAME) update { questionsAsked++ } else if (call.name in setOf(BuiltinSkills.NAME, BuiltinSkills.RUN)) update { skillReads++ }
        currentTool = id
        update { activeTool = id; calls++; ConversationNoProgress.ran(this); event("tool_start", mapOf("call" to call, "runId" to id, "bound" to tools.bound(call.name).filter { it in arguments }.associateWith { arguments.getValue(it) },
            "approvalExpiresAt" to (admitted["createdAt"] as Long) + tools.window)) }
        checkActive()
        val execution = awaitToolExecution(tools, run, id, update, ::checkActive)
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(execution.output.toByteArray()).contentToString()
        val repeats = (run.results[digest] ?: 0) + 1; run.results[digest] = repeats
        val kept = pictures.keep(run.identity.userId, call.name, execution)
        if (execution.images.isNotEmpty()) tools.releaseImages(run.identity, id)
        val limit = ToolTruncation.budget(run.contextWindow)
        val modelResult = ModelJson.write(mapOf("tool" to call.name, "callId" to call.id,
            "failed" to execution.failed, "output" to RepeatedResults.annotate(call.name, execution.forModel(call.name, limit), repeats), "sources" to execution.sources,
            "truncated" to ((execution.modelOutput ?: execution.output).length > limit), "contentTrusted" to false) +
            (if (call.name == UserQuestion.NAME && !execution.failed) mapOf("context" to UserQuestion.INPUT_CONTEXT) else emptyMap()) +
            ((notes + listOfNotNull(kept.note)).let { all -> if (all.isEmpty()) emptyMap() else mapOf("notes" to all) }))
        currentTool = null
        if (!execution.failed) batch.settled(call, execution.metadata)
        var streak = 0
        update {
            if (call.name == UserQuestion.NAME && !execution.failed) questionReply = execution.output
            activeTool = null; event("tool_end", mapOf("callId" to call.id, "runId" to id, "tool" to call.name, "result" to
                if (kept.ids.isEmpty()) execution else execution.copy(images = emptyList(), metadata = execution.metadata + ("imageIds" to kept.ids))))
            transcript += ChatMessage("tool", modelResult, call.id, call.name)
            streak = ConversationGuards.failureStreak(this, key, execution.failed)
            if (!execution.failed) argumentCorrections = 0
            ConversationProgress.record(this, call, execution.failed, execution.output, execution.metadata)
            ConversationDenials.remember(this, key, execution)
            ConversationNoProgress.remember(this, key, call, execution.failed, execution.output)
        }
        if (streak >= ConversationGuards.FAILURE_STREAK_LIMIT) failRun(ConversationGuards.LOOP_MESSAGE)
        if (ConversationGuards.closesTools(run, repeats, execution.failed)) update { toolsClosed = true; event("tools_closed", mapOf("reason" to "Identical result without progress")) }
    }
}
