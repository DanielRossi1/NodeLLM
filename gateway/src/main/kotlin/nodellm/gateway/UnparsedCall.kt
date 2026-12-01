package nodellm.gateway

/**
 * Detects call markup that the parser did not turn into a call, outside code fences. Zero-width characters are
 * tolerated because a broken copy of the markup must not be shown as the answer. Closing tags count too: a
 * `</tool_call>` without a call means the model meant to call a tool, so it is a malformed call, not an answer.
 */
internal object UnparsedCall {
    private val fences = Regex("(?ms)^\\s*(`{3,}|~{3,}).*?^\\s*\\1")
    private val markup = Regex("<[\\u200B\\u2060\\uFEFF]?\\s*/?\\s*(function|tool_call)\\b")

    fun mentions(text: String): Boolean = markup.containsMatchIn(fences.replace(text, ""))
}
