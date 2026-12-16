package nodellm.core

/**
 * The system line that names the master's enabled external MCP servers, so the model searches them with mcp.tools instead of
 * assuming they do not exist. Server names are untrusted text: [label] cleans and cuts each one, and [line] frames the list as
 * an untrusted span, so a name reads as data even when it looks like an instruction.
 */
object ExternalServerNotice {
    const val FIND_TOOL = "mcp.tools"
    const val CALL_TOOL = "mcp.call"
    /** Most names the line lists; the rest are counted. */
    const val LISTED = 5
    const val NAME_CHARACTERS = 40
    private const val NONE = "unnamed server"
    private val UNSAFE = Regex("[\\p{Cc}\\p{Cf}\\p{Co}\\p{Cs}\\p{Zl}\\p{Zp}\\s]+")

    /** [name] as the prompt shows it: control, format, private-use and white-space runs become one space, and the rest is cut to [NAME_CHARACTERS] code points. */
    fun label(name: String): String {
        val clean = name.replace(UNSAFE, " ").trim()
        if (clean.isEmpty()) return NONE
        if (clean.codePointCount(0, clean.length) <= NAME_CHARACTERS) return clean
        return clean.substring(0, clean.offsetByCodePoints(0, NAME_CHARACTERS - 3)).trimEnd() + "..."
    }

    /** The line for the enabled external [servers], or null when there are none or the turn does not offer both MCP tools. */
    fun line(servers: List<String>, offered: Set<String>): String? {
        if (servers.isEmpty() || FIND_TOOL !in offered || CALL_TOOL !in offered) return null
        val listed = PromptSpans.untrusted(servers.take(LISTED).joinToString(", ") { label(it) })
        val more = servers.size - LISTED
        return "External MCP servers: $listed${if (more > 0) " and $more more" else ""}. " +
            "Use $FIND_TOOL with a short English query to find their tools, then $CALL_TOOL."
    }
}
