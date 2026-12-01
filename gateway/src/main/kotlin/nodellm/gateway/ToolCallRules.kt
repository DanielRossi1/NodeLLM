package nodellm.gateway

import nodellm.core.ModelTool

/**
 * Rules shared by the forced tool-call grammars. A value is any text that does not contain the parameter's closing delimiter,
 * however long it is; the generation step limit is the only bound. For JSON, string values follow the JSON string grammar.
 */
internal object ToolCallRules {
    const val JSON_RULES = """
tc-ws ::= [ \t\n\r]{0,16}
tc-json-char ::= [^"\\\x00-\x1f] | "\\" (["\\/bfnrt] | "u" [0-9a-fA-F] [0-9a-fA-F] [0-9a-fA-F] [0-9a-fA-F])
tc-json-string ::= "\"" tc-json-char* "\""
"""

    /**
     * Rules named `tc-value` for text that never contains [delimiter]; see [avoidRules].
     */
    fun valueRules(delimiter: String): String = avoidRules("tc-value", "tc-value", listOf(delimiter))

    /**
     * Rules for text that never contains any of [patterns], as an Aho-Corasick automaton written as GBNF. The states are the proper
     * prefixes of the patterns, numbered by length and named `[stateName]-s<n>`; a character that completes a pattern is forbidden,
     * any other character moves to the longest prefix that the text now ends with. Every state may end, so the text can stop anywhere
     * before the caller writes a pattern. The start rule [start] is the state 0 rule, or, with [nonEmpty], state 0 without the empty text.
     */
    fun avoidRules(stateName: String, start: String, patterns: List<String>, nonEmpty: Boolean = false): String {
        val prefixes = patterns.flatMap { pattern -> pattern.indices.map { pattern.substring(0, it) } }.distinct()
            .sortedWith(compareBy({ it.length }, { it }))
        val chars = patterns.joinToString("").toSet()
        val excluded = chars.joinToString("") { "\\x%02x".format(it.code) }
        fun alternatives(state: String, emptyAllowed: Boolean): String {
            val items = mutableListOf<String>()
            for (char in chars) {
                val next = nextState(patterns, prefixes, state, char) ?: continue
                items += GbnfText.literal(char.toString()) + " $stateName-s${prefixes.indexOf(next)}"
            }
            items += "[^$excluded] $stateName-s0"
            if (emptyAllowed) items += "\"\""
            return items.joinToString(" | ")
        }
        return buildString {
            for ((index, state) in prefixes.withIndex()) append("$stateName-s$index ::= ").append(alternatives(state, true)).append('\n')
            if (nonEmpty) append("$start ::= ").append(alternatives("", false)).append('\n')
            else append("$start ::= $stateName-s0\n")
        }
    }

    /** The longest proper prefix that the text ends with after [char] from [state]; null when that completes a pattern. */
    private fun nextState(patterns: List<String>, prefixes: List<String>, state: String, char: Char): String? {
        val text = state + char
        if (patterns.any { text.endsWith(it) }) return null
        return prefixes.last { text.endsWith(it) }
    }

    /**
     * The arguments of [tool] in declared order: a required one always appears, an optional one may be left out. [separator]
     * goes before every argument that follows an emitted one, and [item] renders one argument from its name.
     */
    fun sequence(tool: ModelTool, separator: String, item: (String) -> String): String = sequence(tool, separator, item, 0, false)

    private fun sequence(tool: ModelTool, separator: String, item: (String) -> String, index: Int, started: Boolean): String {
        val arguments = tool.arguments
        if (index == arguments.size) return ""
        val name = arguments[index].first
        val taken = (if (started) " $separator " else " ") + item(name) + sequence(tool, separator, item, index + 1, true)
        if (name !in tool.optional) return taken
        val skipped = sequence(tool, separator, item, index + 1, started)
        return if (skipped.isEmpty()) " ($taken )?" else " ($taken | $skipped )"
    }
}
