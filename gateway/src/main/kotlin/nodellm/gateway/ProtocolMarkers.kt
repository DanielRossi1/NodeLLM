package nodellm.gateway

/**
 * Protocol markup that a model may emit without a call: closing call tags, parameter and function tags, chat-template control
 * tokens, and reasoning markers. Visible answers never show it, but code keeps its text: a fenced or inline example of the syntax is content.
 * A closing tag without an opening one is a broken call, handled by [UnparsedCall] before any answer is accepted.
 */
internal object ProtocolMarkers {
    /** Shown in place of a call that was refused or not executed; its markup and arguments are never shown. */
    const val UNEXECUTED_NOTE = "A tool call in this answer was not executed, so its text is not shown."
    private val orphans = Regex("(?i)</?\\s*(tool_call|function|parameter)\\b[^>\\n]{0,80}>|<\\|(im_start|im_end|endoftext)\\|>")
    private val partialTail = Regex("(?i)<(/?)\\s*([a-z_]*)[^<>]*$")
    private val knownNames = listOf("tool_call", "function", "parameter", "think")
    private val callOpening = Regex("(?i)</?\\s*(tool_call|function|parameter)\\b")
    private val fence = Regex("(?m)^[ \\t]*(`{3,}|~{3,})")

    /** The text without orphan protocol and reasoning markers outside code, and without an unfinished marker at its end. */
    fun strip(text: String): String = withoutPartialTail(CodeSpans.mapOutside(text) { ReasoningText.removeMarkers(orphans.replace(it, "")) }).trimEnd()

    /** An answer that tried a call the node did not execute: everything from the first call markup outside closed code is cut,
     *  with an unclosed fence the call opened. Its arguments (a path, a language) are part of the call, so they go too. */
    fun withoutUnexecutedCall(text: String): String {
        val kept = beforeCall(text) ?: return text
        return if (kept.isEmpty()) UNEXECUTED_NOTE else kept + "\n\n" + UNEXECUTED_NOTE
    }

    /** The prose before the first call markup outside code (and before the fence that call opened), trimmed; null when there is no call. */
    fun beforeCall(text: String): String? {
        val cut = callOpening.findAll(text).firstOrNull { !CodeSpans.isCode(text, it.range.first) }?.range?.first ?: return null
        val before = text.substring(0, cut)
        return before.substring(0, openFenceStart(before).takeIf { it >= 0 } ?: before.length).trimEnd()
    }

    /** Start of the fence still open at the end of [text], or -1 when every fence is closed. */
    private fun openFenceStart(text: String): Int {
        var open: MatchResult? = null
        for (match in fence.findAll(text)) {
            val current = open
            val marker = match.groupValues[1]
            open = when {
                current == null -> match
                marker[0] == current.groupValues[1][0] && marker.length >= current.groupValues[1].length -> null
                else -> current
            }
        }
        return open?.range?.first ?: -1
    }

    /** An unfinished tag at the very end (`</parameter`, `<tool_ca`) is held back, never shown; code keeps its text. */
    fun withoutPartialTail(text: String): String {
        val match = partialTail.find(text) ?: return text
        val name = match.groupValues[2].lowercase()
        val unfinished = name.length >= 3 && knownNames.any { it.startsWith(name) }
        return if (unfinished && !CodeSpans.isCode(text, match.range.first)) text.substring(0, match.range.first) else text
    }
}
