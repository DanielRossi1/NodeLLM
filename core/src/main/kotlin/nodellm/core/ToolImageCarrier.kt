package nodellm.core

/**
 * The node's own user-role message that carries the pictures a tool produced. It is not a request of the user, so every
 * "latest user turn" rule must skip it: the request, its client instructions and its per-turn tail stay on the real request.
 */
object ToolImageCarrier {
    const val PREFIX = "[Image returned by tool "

    /** True for a picture carrier: a user message with the node's marker text and at least one image. */
    fun isCarrier(message: ChatMessage): Boolean = message.role == "user" && message.images.isNotEmpty() && message.content.startsWith(PREFIX)

    /** True for a message the user wrote: a user message that is not a picture carrier. */
    fun isRequest(message: ChatMessage): Boolean = message.role == "user" && !isCarrier(message)

    /** Index of the user's latest request, skipping picture carriers; -1 when there is none. */
    fun latestRequestIndex(messages: List<ChatMessage>): Int = messages.indexOfLast { isRequest(it) }
}
