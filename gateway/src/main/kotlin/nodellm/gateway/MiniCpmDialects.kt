package nodellm.gateway

import nodellm.core.ToolProtocols

/**
 * MiniCPM turns that carry a call in another common dialect. The MiniCPM parser runs first; when it yields no calls, Qwen XML
 * (`<function=NAME><parameter=ARG>`, with or without the `<tool_call>` wrapper) and then Hermes JSON are tried, each strict on
 * its own. The first dialect that yields calls wins and is named in [ModelTurn.protocol]; otherwise the primary result stands.
 */
internal object MiniCpmDialects {
    fun parse(output: String, prefilled: Boolean = false, scope: String = ""): ModelTurn {
        val primary = runCatching { MiniCpmToolParser.parse(output, prefilled, scope) }
        primary.getOrNull()?.takeIf { it.calls.isNotEmpty() }?.let { return it.copy(protocol = ToolProtocols.MINICPM_XML) }
        alternative(output, prefilled, scope)?.let { return it }
        return primary.getOrThrow().copy(protocol = ToolProtocols.MINICPM_XML)
    }

    private fun alternative(output: String, prefilled: Boolean, scope: String): ModelTurn? {
        val candidates = buildList {
            if ("<function=" in output) add(ToolProtocols.QWEN_XML to { QwenXmlToolParser.parse(wrapBareQwen(output), prefilled, scope) })
            if ("<tool_call>" in output) add(ToolProtocols.HERMES_JSON to { HermesJsonToolParser.parse(output, prefilled, scope) })
        }
        for ((protocol, parse) in candidates) {
            val turn = runCatching { parse() }.getOrNull()?.takeIf { it.calls.isNotEmpty() } ?: continue
            ToolCallDiagnostics.dialect(ToolProtocols.MINICPM_XML, protocol)
            return turn.copy(protocol = protocol)
        }
        return null
    }

    /** A bare Qwen call gets the wrapper the strict Qwen parser requires; output that already has one is left unchanged. */
    private fun wrapBareQwen(output: String): String = if ("<tool_call>" in output) output
        else output.replace("<function=", "<tool_call><function=").replace("</function>", "</function></tool_call>")
}
