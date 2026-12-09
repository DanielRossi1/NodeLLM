package nodellm.gateway

import nodellm.core.ArgumentType
import nodellm.core.ModelTool

/**
 * GBNF for one typed argument value, so the grammar admits only text that [ArgumentType.coerce] reads. Untyped text keeps the
 * existing value rules unchanged. An integer's range is checked by coercion, not by the grammar.
 */
internal object ArgumentGrammar {
    /** The value of an XML call argument; the caller writes the closing tag. */
    fun xml(tool: ModelTool, name: String): String = expression(tool.typeOf(name), " tc-value ", json = false)

    /** The value of a Hermes argument: a JSON string whose text reads as the type. */
    fun json(tool: ModelTool, name: String): String = expression(tool.typeOf(name), "tc-json-string", json = true)

    /** True when an XML grammar uses the JSON string rules (a typed list), so the caller must append [ToolCallRules.JSON_RULES]. */
    fun needsJsonRules(tools: List<ModelTool>): Boolean = tools.any { tool -> tool.types.values.any { it == ArgumentType.TextList } }

    private fun expression(type: ArgumentType, free: String, json: Boolean): String = when (type) {
        ArgumentType.Text -> free
        is ArgumentType.Integer -> wrap(" \"-\"? [0-9]{1,18} ", json)
        ArgumentType.Boolean -> wrap(" (\"true\" | \"false\") ", json)
        is ArgumentType.Choice -> " (" + type.values.joinToString(" | ") { GbnfText.literal(if (json) "\"" + escapeJson(it) + "\"" else it) } + ") "
        ArgumentType.TextList -> if (json) free else " \"[\" tc-ws (tc-json-string (tc-ws \",\" tc-ws tc-json-string)*)? tc-ws \"]\" "
    }

    private fun wrap(body: String, json: Boolean): String = if (json) " ${GbnfText.literal("\"")} $body ${GbnfText.literal("\"")} " else body

    private fun escapeJson(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\t", "\\t").replace("\n", "\\n")
}
