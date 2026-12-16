package nodellm.gateway

import nodellm.core.*

internal object ConversationPresentation {
    const val UNPARSED_MESSAGE = "Tool call could not be parsed; nothing was executed."
    const val LENGTH_MESSAGE = "The output limit ended the tool call before it was complete; nothing ran. Raise the output limit or lower the thinking effort."
    /** Room needed for one more complete call after a cut-off turn; less would only repeat the cut. */
    const val MINIMUM_RETRY_TOKENS = 256
    const val MAX_CONTINUATIONS = 4
    const val CONTINUATION_MESSAGE = "The previous answer was cut by the output limit. Continue exactly where it stopped, without repeating earlier text."

    /** At most one format correction in this live request; never replay a tool or restart a lost run. */
    /** [callsBlocked]: the step bans tool calls, so a question it cannot open is not requested (a missing drawing still is). */
    fun correction(run: ConversationRun, text: String, reason: FinishReason, callsBlocked: Boolean = false): Boolean {
        if (reason != FinishReason.STOP || run.responseCorrections > 0 || run.steps + 1 >= run.maximumSteps ||
            run.remainingTokens() < 128) return false
        val kind = VisualFormatting.kind(run.request.messages.lastOrNull { it.role == "user" }?.content ?: "")
        if (run.questionsAsked == 0 && run.schemas.any { it.name == UserQuestion.NAME } && QuestionPresentation.dataRequest(text)) return false
        val missingDrawing = kind != null && !VisualPresentation.hasShape(text, kind)
        // A requested drawing gets a chance to answer instead of showing an unnecessary preference menu.
        if (missingDrawing) return true
        return !callsBlocked && run.questionsAsked == 0 && run.schemas.any { it.name == UserQuestion.NAME } &&
            QuestionPresentation.parse(text) == null && QuestionPresentation.clarification(text)
    }
    /** Malformed call markup (unclosed, nested, too many) gets the same bounded correction as invalid arguments; nothing runs.
     *  A call cut by the output limit (LENGTH) is corrected too while [MINIMUM_RETRY_TOKENS] remain; otherwise the run fails
     *  with the reason, so a retry never starts without room for a call. A fourth malformed attempt in a row also fails the run ([ConversationRun.MAX_ARGUMENT_CORRECTIONS]). */
    fun parse(run: ConversationRun, raw: String, reason: FinishReason, toolsOpen: Boolean, update: (ConversationRun.() -> Unit) -> Unit): ModelTurn? = try {
        val blocked = TurnComplexity.blocksToolCalls(run.turnWeight, toolsOpen)
        val turn = ToolCallParsers.parse(run.protocol, raw, run.reasoningPrefilled, ToolCallIds.turn(run.id, run.steps)).let { ShortTurnCalls.refuse(it, blocked) }
        // Call markup left as text would become the final answer while the tool never ran: outside a blocked turn it is malformed.
        if (turn.refusals.isNotEmpty()) update { recordParseFailure(ToolCallDiagnostics.refused(run.protocol, raw, turn.refusals.first())) }
        if (turn.calls.isEmpty() && UnparsedCall.mentions(turn.text)) {
            if (!blocked) throw ToolProtocolError(UNPARSED_MESSAGE, "call markup left as text: not at a line start, after more than 600 characters of text, or inside a fence")
            // A blocked turn can never run the call, so a retry would only repeat it: the markup is cut here and the prose stays.
            update { recordParseFailure(ToolCallDiagnostics.refused(run.protocol, raw, ShortTurnCalls.REFUSAL)) }
            turn.copy(text = ProtocolMarkers.withoutUnexecutedCall(turn.text), refusals = turn.refusals + ShortTurnCalls.REFUSAL)
        } else turn
    } catch (error: ToolProtocolError) {
        val diagnostic = ToolCallDiagnostics.refused(run.protocol, raw, error.reason)
        update { recordParseFailure(diagnostic) }
        val cut = reason == FinishReason.LENGTH
        val retry = reason == FinishReason.STOP || cut && run.remainingTokens() >= MINIMUM_RETRY_TOKENS
        if (!retry || run.argumentCorrections >= ConversationRun.MAX_ARGUMENT_CORRECTIONS) failRun(if (cut) LENGTH_MESSAGE else error.clientMessage)
        val cause = if (cut) "the output limit ended the call before its closing tag; split large content into smaller calls" else error.message ?: "invalid markup"
        update { argumentCorrections++; transcript += ChatMessage("assistant", raw)
            transcript += ChatMessage("tool", ArgumentCorrection.malformed(cause, toolsOpen, if (toolsOpen) ToolCallInstructions.correctionExample(run.protocol, CodeRunTool.NAME, run.schemas) else null), "malformed-$steps", "invalid_tool_call")
            event("tool_rejected", mapOf("reason" to "Malformed tool call; no execution")) }
        null
    }
    /** A Work answer cut by its step limit (LENGTH, no call) continues in the next step instead of ending the run: the cut text is
     *  kept in [ConversationRun.partialAnswer], the transcript gets the turn and a continuation note, and at most [MAX_CONTINUATIONS]
     *  continuations run. Chat keeps one reply and never continues. Returns true when the run continues. */
    fun continued(run: ConversationRun, reason: FinishReason, text: String, raw: String, update: (ConversationRun.() -> Unit) -> Unit): Boolean {
        if (reason != FinishReason.LENGTH || run.outputBudget == null || text.isBlank() || run.continuations >= MAX_CONTINUATIONS ||
            run.remainingTokens() < MINIMUM_RETRY_TOKENS || run.steps + 1 >= run.maximumSteps) return false
        update { partialAnswer += untrimmed(raw); transcript += ChatMessage("assistant", raw)
            transcript += ChatMessage("tool", CONTINUATION_MESSAGE, "continue-$steps", "continuation"); continuations++
            event("continuation", mapOf("step" to steps)) }
        return true
    }
    /** Answer after the reasoning block, untrimmed: a continuation must keep the spacing the model wrote at the cut. */
    fun untrimmed(raw: String): String = raw.substringAfterLast("</think>", raw)
    /** Final answer of a run: a continued answer joins its cut parts without trimming them; otherwise the turn's own text. */
    fun finalAnswer(run: ConversationRun, turnText: String, raw: String): String =
        if (run.partialAnswer.isEmpty()) ProtocolMarkers.strip(GuidanceEcho.strip(ReasoningText.repeatedAcrossClose(raw) ?: turnText)) else ProtocolMarkers.strip(GuidanceEcho.strip(run.partialAnswer + untrimmed(raw))).trim()
    /** Refused call segments next to valid calls: their reasons go back to the model as a tool result; the valid calls still run. */
    fun refusals(run: ConversationRun, refusals: List<String>) {
        if (refusals.isEmpty()) return
        run.transcript += ChatMessage("tool", "Refused tool call(s), not executed: ${refusals.joinToString("; ")}. The other calls in this turn ran.", "refused-${run.steps}", "invalid_tool_call")
        run.event("tool_rejected", mapOf("reason" to "Refused tool call; the other calls ran"))
    }
    fun question(run: ConversationRun, turn: ModelTurn, reason: FinishReason): ModelTurn {
        if (reason != FinishReason.STOP || run.questionsAsked > 0 || run.schemas.none { it.name == UserQuestion.NAME }) return turn
        val call = QuestionPresentation.parse(turn.text, allowDataFallback = true, scope = ToolCallIds.turn(run.id, run.steps)) ?: return turn
        return turn.copy(text = "", calls = listOf(call))
    }
}
