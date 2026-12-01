package nodellm.core

/**
 * Shortens the prose of an assistant message while keeping its tool calls verbatim. The calls are what the following tool
 * results answer, so they are never cut; a message that is only calls is returned unchanged by its prose budget.
 */
internal object AssistantExcerpt {
    /** Returns [message] with its text before the first call shortened to [budget] characters (head and tail, see [ToolResultExcerpt]). */
    fun shorten(message: ChatMessage, budget: Int): ChatMessage {
        val text = message.content
        if (message.role != "assistant" || text.length <= budget) return message
        val call = text.indexOf(ToolProtocols.CALL_OPENING).let { if (it < 0) text.length else it }
        val prose = text.substring(0, call)
        if (prose.length <= budget) return message
        val shortened = ToolResultExcerpt.shorten(ChatMessage("assistant", prose), budget).content
        return message.copy(content = shortened + text.substring(call))
    }
}
