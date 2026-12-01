package nodellm.gateway

import nodellm.core.*

/**
 * GBNF body defining `answer` that admits exactly one well-formed call to one of the offered tools, in the protocol's own format.
 * It is used only by the action-gate correction step, which keeps the run's thinking mode with a short reasoning cap (see
 * ReasoningStage.FORCED_CALL); a protocol without a grammar here returns null, and the step then stays unconstrained as before.
 */
object ToolCallGrammar {
    fun compile(protocol: String?, tools: List<ModelTool>): String? {
        if (tools.isEmpty()) return null
        return when (protocol) {
            ToolProtocols.QWEN_XML, ToolProtocols.GENERIC -> ToolCallGrammarXml.qwen(tools)
            ToolProtocols.MINICPM_XML -> ToolCallGrammarXml.minicpm(tools)
            ToolProtocols.HERMES_JSON -> ToolCallGrammarJson.hermes(tools)
            else -> null
        }
    }
}
