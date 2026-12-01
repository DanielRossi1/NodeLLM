package nodellm.gateway

/**
 * Text around tool calls. Prose may come before a call, on the same line or after any length, and calls may sit inside
 * Markdown fences; only whitespace and fence markers may separate calls or follow the last one.
 */
internal object ToolCallLayout {
    private val fenceLine = Regex("""(?m)^[ \t]*(`{3,}|~{3,})[^\n]*$""")

    /** The prose before a call, without fence markers. */
    fun prose(prefix: String): String = fenceLine.replace(prefix, "").trim()

    /** True when [gap] holds nothing but whitespace and fence markers. */
    fun blank(gap: String): Boolean = fenceLine.replace(gap, "").isBlank()

    /** True when [text] contains a fence line. */
    fun hasFence(text: String): Boolean = fenceLine.containsMatchIn(text)

    /** True when [prefix] leaves a Markdown fence open: an odd number of fence lines. */
    fun opensFence(prefix: String): Boolean = fenceLine.findAll(prefix).count() % 2 == 1
}
