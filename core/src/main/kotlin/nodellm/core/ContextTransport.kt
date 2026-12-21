package nodellm.core

data class ContextTail(val messages: List<ChatMessage>, val removedMessages: Int, val removedTurns: Int)
class ContextTransportOverflow : PromptPreparationRejected("The last turn exceeds the transport limit. Shorten the message or tool outputs.")

/** Character/message caps protect transport and template work; they are never reported as token counts. */
object ContextTransport {
    fun tail(messages: List<ChatMessage>, maximumMessages: Int = 64, maximumCharacters: Int = 32000): ContextTail {
        require(maximumMessages > 0 && maximumCharacters > 0 && messages.isNotEmpty())
        var start = 0
        fun fits() = messages.size-start <= maximumMessages && messages.drop(start).sumOf { it.content.length.toLong() } <= maximumCharacters
        while (!fits()) {
            val next = messages.indices.firstOrNull { it > start && ToolImageCarrier.isRequest(messages[it]) } ?: throw ContextTransportOverflow()
            start = next
        }
        return ContextTail(messages.drop(start),start,messages.take(start).count(ToolImageCarrier::isRequest))
    }
}
