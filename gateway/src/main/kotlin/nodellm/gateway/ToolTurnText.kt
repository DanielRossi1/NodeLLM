package nodellm.gateway

/** Reasoning split shared by the tool parsers: the template may open `<think>` itself, so the output can start inside it. */
internal object ToolTurnText {
    /**
     * The answer text without its reasoning, and the reasoning itself (null when empty). [prefilled] tells whether the template
     * opened the reasoning block, which decides where the reasoning ends (see [ReasoningText.prefixEnd]).
     */
    fun split(output: String, prefilled: Boolean = false): Pair<String, String?> {
        val text = output.trim()
        val close = ReasoningText.prefixEnd(text, prefilled)
        if (close >= 0) return ReasoningText.stripOrphans(text.substring(close + ReasoningText.CLOSE.length)).trim() to
            text.substring(0, close).removePrefix(ReasoningText.OPEN).trim().ifEmpty { null }
        if (text.startsWith(ReasoningText.OPEN)) throw ToolProtocolError("Reasoning interrupted: no calls were executed")
        return ReasoningText.stripOrphans(text) to null
    }
}
