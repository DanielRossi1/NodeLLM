package nodellm.gateway

import nodellm.core.*
internal class ConversationDriver(private val jobs: JobEngine, private val tools: ToolBroker,
                                  private val update: (ConversationRun.() -> Unit) -> Unit,
                                  private val active: () -> Boolean,
                                  /** Where the pictures a tool produces are kept for their owner; null keeps none. */
                                  attachments: Attachments? = null,
                                  /** Project paths at the end of the run, for the final claim check; null when the run has no project. */
                                  private val projectFiles: () -> Set<String>? = { null }) {
    private var currentJob: String? = null
    private val step = ConversationToolStep(tools, update, active, attachments)
    fun run(run: ConversationRun) {
        try { if (!ConversationModelWait(jobs, update, active).ready(run)) return
            while (true) {
                checkActive()
                requireRun(run.steps < run.maximumSteps) { "Step limit reached; no further calls were executed." }
                requireRun(run.remainingTokens() > 0) { "Response token budget exhausted." }
                val loaded = jobs.models.firstOrNull { run.request.model == null || it.id == run.request.model }
                val parameters = ConversationParameters.prepare(run, run.stepTokens(loaded?.contextSize))
                // Warning only (KvPrecisionNote): recorded once per run, the run itself is unchanged.
                KvPrecisionNote.forRun(loaded?.kvCache, parameters.tools.isNotEmpty())?.takeIf { run.progress.kvNote == null }?.let { note ->
                    update { progress.kvNote = note; event("kv_precision", mapOf("note" to note)) } }
                requireRun(run.request.parameters.rollingContext || run.transcript.size <= 64 && run.transcript.sumOf { it.content.length } <= 64_000) { "Context is too long: open a new chat." }
                // A momentarily full queue is transient (other runs/jobs finish): wait for a place instead of failing the whole run.
                val job = submitTurn(run, parameters)
                currentJob = job.id
                update { activeJob = job.id; progress.forcedTools = null; state = "GENERATING"; steps++; event("generation_start", mapOf("jobId" to job.id, "step" to steps)) }
                checkActive()
                var offset = 0
                while (true) {
                    checkActive()
                    val progress = jobs.awaitUpdate(run.identity, job.id, offset, 100) ?: failRun("Request revoked or unavailable")
                    offset = progress.nextOffset
                    if (progress.state !in setOf(JobState.QUEUED, JobState.RUNNING)) break
                }
                val result = jobs.result(run.identity, job.id) ?: error("Result unavailable")
                requireRun(result["state"] == JobState.COMPLETED) { result["error"]?.toString() ?: "Generation interrupted" }
                val outcome = result["outcome"] as? GenerationOutcome ?: failRun("Token usage unavailable")
                val spent = outcome.completionTokens ?: failRun("Token usage unavailable")
                requireRun(spent in 0..parameters.maximumTokens) { "Invalid token count" }
                // A repetition stop is a stop: the text before the loop is kept, and only a second one in a row fails the run.
                val repeated = outcome.reason == FinishReason.REPETITION
                requireRun(!repeated || run.progress.repetitions == 0) { ConversationRepetition.FAILED_TWICE }
                val raw = (result["output"] as String).let { if (repeated) ConversationRepetition.keep(it) else it }
                val reason = if (repeated) FinishReason.STOP else outcome.reason
                currentJob = null
                update { activeJob = null; completionTokens += spent; promptTokens += outcome.promptTokens ?: 0; if (outcome.promptFallback) promptFallbacks++; contextWindow = outcome.contextWindow; finishReason = outcome.reason; recordTurn(outcome, spent)
                    progress.repetitions = if (repeated) progress.repetitions + 1 else 0 }
                requireRun(parameters.visualOutputFormat == VisualOutputFormat.NONE || outcome.reason == FinishReason.STOP) { "Structured visual output was interrupted before completion." }
                val cutReasoning = if (reason == FinishReason.LENGTH) ReasoningText.cutInside(raw, run.reasoningPrefilled) else null
                val parsed = if (parameters.visualOutputFormat != VisualOutputFormat.NONE) VisualCorrection.turn(raw)
                    // A cut inside the reasoning has no call and no answer: it goes to the reasoning resume, never to the malformed-call correction, and a cut prefilled block is not shown as the answer.
                    else if (cutReasoning != null) ModelTurn("", emptyList(), cutReasoning.ifEmpty { null })
                    else if (parameters.tools.isEmpty() && run.calls == 0) ModelTurn(ReasoningText.answer(raw, run.reasoningPrefilled), emptyList()) else ConversationPresentation.parse(run, raw, reason, parameters.tools.isNotEmpty(), update) ?: continue
                // A SHORT turn that tried a call ends after this step: the refusal is not fed back, no further step runs and the
                // final gate is skipped, so the model's own visible text is the answer.
                if (parsed.refusals.isNotEmpty() && TurnComplexity.blocksToolCalls(run.turnWeight, parameters.tools.isNotEmpty())) {
                    val answer = ConversationPresentation.finalAnswer(run, parsed.text, raw).ifBlank { ConversationNoAnswer.refused(parsed.refusals) }
                    update { ConversationCompletion.finish(this, raw, answer) }
                    return
                }
                // Tools closed but the model still calls one: nothing runs and the step is repeated without tools. The run fails only
                // after ConversationGuards.STERILE_FINAL_LIMIT such steps; the run then answers from its own results (ConversationClosedAnswer).
                if (parameters.tools.isEmpty() && (run.calls > 0 || run.toolsClosed) && parsed.calls.isNotEmpty()) {
                    val refusal = if (run.calls >= run.maximumCalls) "The ${run.maximumCalls}-tool-call limit was reached: no further tools ran."
                        else "The model kept requesting tools instead of answering; nothing more was executed."
                    if (run.progress.sterileFinal + 1 >= ConversationGuards.STERILE_FINAL_LIMIT) {
                        val answer = ConversationClosedAnswer.build(run, parsed.text, refusal, projectFiles)
                        update { ConversationCompletion.finish(this, raw, answer) }
                        return
                    }
                    update { progress.sterileFinal++; transcript += ChatMessage("assistant", raw)
                        transcript += ChatMessage("tool", "Tools are closed: the call was not executed. Answer now with the results already obtained.", "closed-$steps", "tool_closed")
                        event("tool_rejected", mapOf("reason" to "Tools are closed; no execution")) }
                    continue
                }
                val callsBlocked = parameters.callsBlocked || TurnComplexity.blocksToolCalls(run.turnWeight, parameters.tools.isNotEmpty())
                if (parsed.calls.isEmpty() && ConversationPresentation.correction(run, parsed.text, reason, callsBlocked)) {
                    update { responseCorrections++; transcript += ChatMessage("assistant", raw); event("response_format_correction") }; continue
                }
                val turn = if (parsed.calls.isEmpty() && parameters.tools.any { it.name == UserQuestion.NAME }) ConversationPresentation.question(run, parsed, reason) else parsed
                turn.reasoning?.let { text -> update { if (reasoning.size < 8) reasoning += text.take(16_384) } }
                if (turn.calls.isEmpty() && ConversationPresentation.continued(run, reason, turn.text, raw, update)) continue
                // An answer that only announces its next action gets one re-prompt per user turn: call the tool now, or answer.
                val plan = if (turn.calls.isEmpty()) PlanAnnouncement.reprompt(turn.text, parameters.tools.map { it.name }, callsBlocked,
                    reason == FinishReason.STOP, run.progress.planReprompts, run.steps + 1 < run.maximumSteps && run.remainingTokens() >= PlanAnnouncement.MINIMUM_TOKENS) else null
                if (plan != null) { update { progress.planReprompts++; transcript += ChatMessage("assistant", raw); transcript += ChatMessage("user", plan)
                    event("plan_reprompt", mapOf("step" to steps)) }; continue }
                if (turn.calls.isEmpty()) {
                    if (ConversationReasoningResume.applies(run, outcome.reason, turn.text)) { update { ConversationReasoningResume.resume(this, turn.reasoning ?: raw) }; continue }
                    val text = turn.text.ifBlank { if (repeated) ConversationRepetition.STOPPED_ANSWER else "" }
                    requireRun(text.isNotBlank()) { when (outcome.reason) { FinishReason.LENGTH -> "Response stopped during reasoning: lower the thinking effort or increase the output limit."; else -> ConversationNoAnswer.EMPTY } }
                    val request = run.request.messages.lastOrNull { it.role == "user" }?.content.orEmpty()
                    val finding = ConversationFinalGate.review(run, run.schemas.mapTo(mutableSetOf()) { it.name }, request, text, turn.reasoning.orEmpty(), projectFiles)
                    // With tools closed, or calls blocked for this short turn, no correction can run a tool: the notes are still written into the answer.
                    if (finding.problem != ConversationFinalGate.Problem.NONE && ConversationFinalGate.correctionAllowed(run, parameters.tools.isNotEmpty() && !callsBlocked)) {
                        update { progress.finalCorrections++
                        progress.forcedTools = if (finding.problem == ConversationFinalGate.Problem.ACTION_NOT_PERFORMED) finding.forcedTools else null
                        transcript += ChatMessage("assistant", raw); transcript += ChatMessage("user", ConversationFinalGate.correction(finding))
                            event("final_correction", mapOf("reason" to finding.problem.name)) }
                        continue
                    }
                    val answer = ConversationPresentation.finalAnswer(run, text, raw)
                    val counts = ConversationEvidence.countProblems(run.progress, text)
                    val marked = (if (finding.problem == ConversationFinalGate.Problem.NONE) answer else (listOf(ConversationFinalGate.mark(answer, finding)) + finding.notes).filter { it.isNotBlank() }.joinToString("\n\n"))
                        .let { if (counts.isEmpty()) it else (listOf(it) + counts).joinToString("\n\n") }
                    update { ConversationCompletion.finish(this, raw, marked) }
                    return
                }
                requireRun(reason == FinishReason.STOP) { "Call truncated by the token limit: no tools were executed." }
                requireRun(run.remainingTokens() > 0) { "No budget remains to continue after the tool." }
                update { if (parsed.calls.isEmpty()) QuestionRecovery.record(this, parsed.text, turn.calls.single())
                    else { transcript += ChatMessage("assistant", raw); ConversationPresentation.refusals(this, parsed.refusals) } }
                step.beginBatch()
                // Only executed calls use the budget: the limit is checked before each call, so refused calls never close it early.
                turn.calls.forEach { call ->
                    when {
                        run.calls >= run.maximumCalls -> step.skip(call, "the ${run.maximumCalls}-tool-call limit was reached")
                        run.toolsClosed -> step.skip(call, "tools are closed")
                        else -> step.execute(run, ArgumentRepair.repair(run.schemas, call), turn.notes[call.id].orEmpty())
                    }
                }
                step.endBatch()
            }
        } catch (error: Throwable) {
            val stopped = !active() // Checked before the update: a removed project cancels the run inside active().
            val partial = if (stopped) currentJob?.let { InterruptedTurn.streamed(jobs, run.identity, it) } else null
            update {
                state = if (stopped) "CANCELLED" else "FAILED"
                if (stopped) InterruptedTurn.keep(this, partial)
                InterruptedTurn.draftFallback(this, stopped)
                this.error = if (System.nanoTime() >= deadline) "Conversation time limit exceeded." else error.clientMessageOr(error.unexpectedMessage()).take(512)
                event("stopped", mapOf("reason" to this.error))
            }
            // An Error is terminalized too, so no zombie run keeps a slot; only a broken VM must still kill the worker (as in ToolBroker).
            if (error is VirtualMachineError && error !is StackOverflowError) throw error
        } finally {
            currentJob?.let { jobs.cancel(run.identity, it) }
            step.currentTool?.let { tools.cancel(run.identity, it) }
        }
    }
    private fun submitTurn(run: ConversationRun, parameters: nodellm.core.GenerationParameters): Job {
        while (true) {
            checkActive()
            try { return jobs.submit(run.identity, run.request.copy(messages = run.transcript.toList(), parameters = parameters)) }
            catch (error: QueueFull) {
                requireRun(System.nanoTime() < run.deadline) { "Conversation time limit exceeded." }
                Thread.sleep(100)
            }
        }
    }

    private fun checkActive() { requireRun(active()) { "Conversation cancelled or expired, or credential revoked." } }
}
