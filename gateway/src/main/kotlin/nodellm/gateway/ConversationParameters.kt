package nodellm.gateway

import nodellm.core.*

internal object ConversationParameters {
    /** Steps after a tool result think less; after a failed call they keep room for a fix. A correction turn is a first step. */
    private fun stage(run: ConversationRun): ReasoningStage = when {
        run.calls == 0 || run.responseCorrections > 0 -> ReasoningStage.FIRST
        run.lastFailure != null || run.argumentCorrections > 0 -> ReasoningStage.AFTER_FAILURE
        else -> ReasoningStage.AFTER_RESULT
    }

    /** [step] is the output cap of this model turn (see [ConversationRun.stepTokens]). */
    fun prepare(run: ConversationRun, step: Int): GenerationParameters {
        val reserved = run.reservesToolCall()
        // Too little output left for one complete call after reasoning: the last step answers without tools.
        val closing = run.toolsClosed || run.calls >= run.maximumCalls || run.steps + 1 >= run.maximumSteps ||
            reserved && run.remainingTokens() < ReasoningBudget.TOOL_CALL_RESERVE
        val format = if (run.responseCorrections > 0) VisualOutputFormat.forRequest(run.request.messages.lastOrNull { it.role == "user" }?.content ?: "") else VisualOutputFormat.NONE
        val available = if (closing || format != VisualOutputFormat.NONE) emptyList() else UserQuestion.offeredAfter(run.schemas, run.questionsAsked)
        val context = buildList {
            if (run.responseCorrections > 0) add("Correct the response format now. Complete the user's original task with the data already supplied. " +
                "Do not offer a menu of unrelated work or ask about ordinary preferences. For an indispensable missing fact use user.ask with question and choices, " +
                "exactly three suggestions and free text. Plain prose questions do not open the answer UI. Return a JSON object, not an array: " +
                "diagram needs nodes (id,label) and edges (from,to); chart needs type,x,series (name,values). Keep the supplied data.")
            if (run.questionsAsked > 0) add(UserQuestion.followUp(run.questionReply))
            if (closing && run.calls > 0) add("No more tool calls are available. Answer now with the results already obtained; cite sources and state any remaining limitation. Do not describe results you did not receive.")
            ConversationStepNote.renameLine(run)?.let { add(it) }
        }.joinToString("\n\n")
        val base = run.request.parameters
        // Only the action-gate correction is forced; the grammar is empty when the protocol has none, and then the step is unchanged.
        val forced = run.progress.forcedTools
        val grammar = if (forced != null && format == VisualOutputFormat.NONE)
            ToolCallGrammar.compile(run.protocol, available.filter { forced.isEmpty() || it.name in forced }).orEmpty() else ""
        // Step notes change within a run: they go to the latest user turn, so the system message (skills, project context) stays identical.
        val notes = listOf(base.turnNotes, context).filter { it.isNotBlank() }.joinToString("\n\n")
        val reserve = if (reserved && available.isNotEmpty()) minOf(ReasoningBudget.TOOL_CALL_RESERVE, step) else 0
        val closedCalls = run.schemas.isNotEmpty() && available.isEmpty()
        // The same decision as the native prompt's call ban: a closed step, or a SHORT turn with tools offered.
        val blocked = closedCalls || TurnComplexity.blocksToolCalls(run.turnWeight, available.isNotEmpty())
        val (structured, structuredKind) = structuredGrammar(run, grammar, format, blocked)
        return ToolCallInstructions.apply(base.copy(maximumTokens = step, tools = available, turnNotes = notes,
            latestUserReply = run.questionReply, questionAsked = run.questionsAsked > 0, turnWeight = run.turnWeight, visualOutputFormat = format, reasoningReserve = reserve, reasoningStage = if (grammar.isNotEmpty()) ReasoningStage.FORCED_CALL else stage(run),
            // Thinking off ("low") changes the rendered template, so it is set only after a cut inside the reasoning, never for the forced call.
            thinkingEffort = if (run.progress.reasoningOff) "low" else base.thinkingEffort, structuredGrammar = structured, structuredGrammarKind = structuredKind,
            nodeClock = run.nodeClock, callsBlocked = closedCalls,
            builtinTools = if (available.any { it.name == McpCallTool.NAME }) run.builtinTools else emptyList(),
            externalServers = if (available.any { it.name == McpCallTool.NAME } && available.any { it.name == McpFindTool.NAME }) run.externalServers else emptyList()), run.protocol)
    }

    /**
     * A blocked step answers in text: the no-call grammar refuses the openings that the sampler bans only as single tokens. A visual format
     * owns the structured grammar slot; a forced call is combined with nothing, so the skip is logged and the forced grammar stays.
     */
    private fun structuredGrammar(run: ConversationRun, forcedGrammar: String, format: VisualOutputFormat, blocked: Boolean): Pair<String, StructuredGrammarKind?> {
        val forced = forcedGrammar to StructuredGrammarKind.FORCED_CALL.takeIf { forcedGrammar.isNotEmpty() }
        if (!blocked || format != VisualOutputFormat.NONE) return forced
        if (forcedGrammar.isNotEmpty()) {
            ToolCallDiagnostics.sink("Tool call block grammar skipped: a forced call grammar is set (protocol=${run.protocol ?: "none"})")
            return forced
        }
        val noCall = NoToolCallGrammar.compile(run.protocol).orEmpty()
        return noCall to StructuredGrammarKind.NO_CALL.takeIf { noCall.isNotEmpty() }
    }
}
