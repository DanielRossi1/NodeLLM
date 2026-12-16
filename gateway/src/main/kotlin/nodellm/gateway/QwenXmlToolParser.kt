package nodellm.gateway

/**
 * Parses Qwen3.5 tool calls: optional short prose, then `<tool_call><function=NAME><parameter=ARG>value</parameter>` blocks, or the
 * same `<function=` block without the wrapper. A new `<tool_call>` or a second `<function=` starts the next call, which implicitly
 * closes a complete previous one. Each call is judged on its own: a broken call is refused with its own reason while valid siblings
 * still run, and prose after a closed call stays visible text. A call that stops inside a parameter value cuts a turn that continues
 * after it, so the whole turn is refused: the cut may be nested markup.
 */
object QwenXmlToolParser {
    private val callOpening = Regex("<tool_call>|<function=")
    private val parameterOpen = Regex("<parameter=")
    private val parameterClose = Regex("</parameter>")

    fun parse(output: String, prefilled: Boolean = false, scope: String = ""): ModelTurn {
        if (output.toByteArray().size > 131_072) throw ToolProtocolError("Tool response too large")
        val ids = ToolCallIds(scope)
        val (text, reasoning) = ToolTurnText.split(output, prefilled)
        val start = callOpening.find(text)?.range?.first ?: return ModelTurn(text, emptyList(), reasoning)
        val outcome = ToolCallSegments.judge(text, start, openings(text, start),
            cutMayNest = { ToolCallSegments.endsInsideValue(it, parameterOpen, parameterClose) },
            parse = { segment, insideFence -> QwenCallBlock.parse(segment, insideFence, ids) })
        if (outcome.calls.isEmpty()) throw outcome.refusals.first()
        return ModelTurn(outcome.visibleText(ToolCallLayout.prose(text.substring(0, start))), outcome.calls, reasoning,
            refusals = outcome.refusals.map { it.clientMessage })
    }

    /** Every `<tool_call>` after [start], and each `<function=` after the first one of its call (the first starts the call). */
    private fun openings(text: String, start: Int): List<Int> {
        val result = mutableListOf<Int>(); var inCall = text.startsWith("<function=", start)
        for (match in callOpening.findAll(text, start + 1)) {
            val isCall = match.value == "<tool_call>"
            if (isCall || inCall) result += match.range.first
            inCall = !isCall
        }
        return result
    }
}

/** The parser of the tool protocol detected from the model's own template. */
object ToolCallParsers {
    val supported = setOf(nodellm.core.ToolProtocols.MINICPM_XML, nodellm.core.ToolProtocols.QWEN_XML, nodellm.core.ToolProtocols.HERMES_JSON, nodellm.core.ToolProtocols.GENERIC)
    fun parse(protocol: String?, output: String, prefilled: Boolean = false, scope: String = ""): ModelTurn = when (protocol) {
        nodellm.core.ToolProtocols.QWEN_XML, nodellm.core.ToolProtocols.GENERIC -> QwenXmlToolParser.parse(output, prefilled, scope)
        nodellm.core.ToolProtocols.HERMES_JSON -> HermesJsonToolParser.parse(output, prefilled, scope)
        nodellm.core.ToolProtocols.MINICPM_XML -> MiniCpmDialects.parse(output, prefilled, scope)
        else -> throw ToolUnavailable("This model template does not support the verified tools")
    }
}
