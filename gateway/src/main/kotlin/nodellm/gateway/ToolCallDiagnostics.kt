package nodellm.gateway

/** Master-only record of a tool call the parser refused: the precise reason and a bounded raw excerpt. Never sent to other clients. */
data class ToolParseDiagnostic(val protocol: String?, val reason: String, val length: Int, val head: String, val tail: String) {
    fun view(): Map<String, Any?> = mapOf("protocol" to protocol, "reason" to reason, "length" to length, "head" to head, "tail" to tail)
}

object ToolCallDiagnostics {
    const val HEAD_CODE_POINTS = 2048
    const val TAIL_CHARACTERS = 512
    const val EXCERPT_HEAD = 400
    const val EXCERPT_TAIL = 200
    /** Receives one line per refused call or skipped call-block grammar (logcat on the phone); the default keeps host checks silent. */
    @Volatile var sink: (String) -> Unit = {}
    /** Receives a bounded, escaped excerpt of each refused call. The Android app connects it in debug builds only. */
    @Volatile var excerptSink: (String) -> Unit = {}

    fun refused(protocol: String?, raw: String, reason: String): ToolParseDiagnostic {
        val diagnostic = ToolParseDiagnostic(protocol, reason.take(512), raw.length, raw.takeCodePoints(HEAD_CODE_POINTS),
            raw.takeLast(TAIL_CHARACTERS))
        sink("Tool call refused: protocol=${protocol ?: "none"} length=${raw.length} reason=${diagnostic.reason}")
        excerptSink("Tool call excerpt: protocol=${protocol ?: "none"} length=${raw.length} text=\"${excerpt(raw)}\"")
        return diagnostic
    }

    /** The first [EXCERPT_HEAD] and last [EXCERPT_TAIL] characters; control characters are escaped so one call is one line. */
    fun excerpt(raw: String): String {
        val text = if (raw.length <= EXCERPT_HEAD + EXCERPT_TAIL) raw else raw.take(EXCERPT_HEAD) + " ... " + raw.takeLast(EXCERPT_TAIL)
        return escape(text)
    }

    /** Control characters escaped as \\uXXXX so that one excerpt is always one log line. */
    fun escape(text: String): String = buildString {
        for (char in text) {
            if (char < ' ' || char == '\u007f') append("\\u%04x".format(char.code)) else append(char)
        }
    }

    /** Receives one line per rejected tool call: tool, argument field names and the reason. Values never appear. Debug builds only. */
    @Volatile var argumentSink: (String) -> Unit = {}

    fun argumentsRejected(tool: String, arguments: Map<String, String>, reason: String) = argumentSink(argumentsLine(tool, arguments, reason))

    /** The logged line: field names sorted, and every argument value in the reason replaced by "<value>". */
    internal fun argumentsLine(tool: String, arguments: Map<String, String>, reason: String): String {
        val fields = arguments.keys.sorted().joinToString(",") { it.take(64) }
        var clean = reason.take(300)
        for (value in arguments.values.filter { it.isNotEmpty() }.sortedByDescending { it.length }) clean = clean.replace(value, "<value>")
        return "Tool arguments rejected: tool=${tool.take(64)} fields=[$fields] reason=$clean"
    }

    fun dialect(declared: String, used: String) = sink("Tool call dialect fallback: declared=$declared used=$used")
    /** A call whose synonym argument name was renamed to the canonical one: field names only, never the value. */
    fun healed(tool: String, from: String, to: String) = sink("Tool arguments healed: tool=${tool.take(64)} field=${from.take(64)} -> ${to.take(64)}")
}
