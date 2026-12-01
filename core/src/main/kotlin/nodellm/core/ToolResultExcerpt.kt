package nodellm.core

/** Keeps the head and tail of a long tool result; the omitted count stays in the text the model reads. */
internal object ToolResultExcerpt {
    /** Largest first: a degraded prompt tries each smaller excerpt before it drops any message. */
    val LEVELS = listOf(2000, 800, 300, 100, 0)
    /** Budget that leaves a message unchanged. */
    const val UNCHANGED = Int.MAX_VALUE

    /** Returns [message] unchanged when it fits [budget] characters; otherwise head and tail within the budget, never splitting a surrogate pair. */
    fun shorten(message: ChatMessage, budget: Int): ChatMessage {
        val text = message.content
        if (text.length <= budget) return message
        val headBudget = budget * 2 / 3
        val head = if (headBudget in 1 until text.length && Character.isHighSurrogate(text[headBudget - 1])) headBudget - 1 else headBudget
        val tailStart = (text.length - (budget - headBudget)).let {
            if (it in 1 until text.length && Character.isLowSurrogate(text[it])) it + 1 else it
        }.coerceAtLeast(head)
        val omitted = tailStart - head
        return message.copy(content = text.substring(0, head) + "\n[… $omitted chars omitted]\n" + text.substring(tailStart))
    }
}
