package nodellm.gateway

import nodellm.core.ModelTool

/** Hermes layout: `<tool_call>{"name": NAME, "arguments": {...}}</tool_call>`, with every argument a bounded JSON string. */
internal object ToolCallGrammarJson {
    fun hermes(tools: List<ModelTool>): String {
        val branches = tools.joinToString(" | ") { tool ->
            GbnfText.literal("\"name\"") + " tc-ws \":\" tc-ws " + GbnfText.literal("\"${tool.name}\"") + " tc-ws \",\" tc-ws " +
                GbnfText.literal("\"arguments\"") + " tc-ws \":\" tc-ws \"{\" tc-ws " +
                ToolCallRules.sequence(tool, " tc-ws \",\" tc-ws ") { arg ->
                    GbnfText.literal("\"$arg\"") + " tc-ws \":\" tc-ws " + ArgumentGrammar.json(tool, arg)
                } + " tc-ws \"}\""
        }
        return "answer ::= " + GbnfText.literal("<tool_call>") + " tc-ws \"{\" tc-ws ($branches) tc-ws \"}\" tc-ws " +
            GbnfText.literal("</tool_call>") + "\n" + ToolCallRules.JSON_RULES
    }
}
