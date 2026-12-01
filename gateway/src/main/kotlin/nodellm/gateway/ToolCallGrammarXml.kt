package nodellm.gateway

import nodellm.core.ModelTool

/** The XML call layouts: Qwen3.5 (`<tool_call><function=NAME>`) and MiniCPM (`<function name="NAME">`), as the instructions show them. */
internal object ToolCallGrammarXml {
    /** Qwen3.5 values end at `</parameter>`, which the parser also treats as the closing tag. */
    fun qwen(tools: List<ModelTool>): String {
        val branches = tools.joinToString(" | ") { tool ->
            GbnfText.literal("<function=${tool.name}>\n") + " " + ToolCallRules.sequence(tool, "") { arg ->
                GbnfText.literal("<parameter=$arg>\n") + " tc-value " + GbnfText.literal("\n</parameter>\n")
            } + " " + GbnfText.literal("</function>\n")
        }
        return "answer ::= " + GbnfText.literal("<tool_call>\n") + " ($branches) " + GbnfText.literal("</tool_call>") + "\n" +
            ToolCallRules.valueRules("</parameter>")
    }

    /** MiniCPM's parser closes a value at `</param>` or `</parameter>`; any value containing `</param` is therefore refused. */
    fun minicpm(tools: List<ModelTool>): String {
        val branches = tools.joinToString(" | ") { tool ->
            GbnfText.literal("<function name=\"${tool.name}\">") + " " + ToolCallRules.sequence(tool, "") { arg ->
                GbnfText.literal("<param name=\"$arg\">") + " tc-value " + GbnfText.literal("</param>")
            } + " " + GbnfText.literal("</function>")
        }
        return "answer ::= ($branches)\n" + ToolCallRules.valueRules("</param")
    }
}
