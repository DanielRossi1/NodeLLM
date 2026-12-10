package nodellm.gateway

import com.google.gson.JsonObject
import nodellm.core.ChatMessage
import nodellm.core.Identity

/** A continuation whose earlier turns are neither in the run journal nor in the saved chat. Mapped to 409 CONTINUATION_EXPIRED. */
class ConversationExpired(message: String = "The earlier turns of this conversation are no longer available. Send the message again.") :
    IllegalArgumentException(message)

/** Earlier turns of a continuation rebuilt from the saved chat, for runs whose journal the store evicted (it keeps 100 per user). */
internal object ContinuationHistory {
    const val MAXIMUM_EARLIER_MESSAGES = 63
    const val MAXIMUM_EARLIER_CHARACTERS = 32_000

    /** Rebuilds the earlier turns, or throws [ConversationExpired] when the chat is missing or does not end with [current]. */
    fun rebuild(personal: WorkspaceRoutes, identity: Identity, chat: String?, current: String, images: AttachmentImages? = null): List<ChatMessage> {
        val saved = chat?.let { personal.chatMessages(identity, it) } ?: throw ConversationExpired()
        val earlier = earlier(saved, current) { message, ids -> images?.restore(identity.userId, message, ids) ?: message } ?: throw ConversationExpired()
        System.err.println("NodeLLM continuation journal missing; rebuilt from chat history")
        return earlier
    }

    /** The saved exchange before the request's [current] user message, newest turns kept within the transport window; null when [current] is not the last. */
    fun earlier(saved: List<JsonObject>, current: String, restore: (ChatMessage, List<String>) -> ChatMessage = { message, _ -> message }): List<ChatMessage>? {
        // Same inclusion rule as the client: incomplete answers, tool rows and errors never re-enter the model's context.
        val exchange = saved.filter { message ->
            message.get("type")?.asString in setOf("user", "assistant") && message.get("complete")?.asBoolean != false
        }
        val last = exchange.lastOrNull() ?: return null
        if (last.get("type").asString != "user" || last.get("text")?.asString?.trim() != current.trim()) return null
        val kept = ArrayDeque<ChatMessage>()
        var characters = 0
        for (message in exchange.dropLast(1).asReversed()) {
            val role = message.get("type").asString
            val content = message.get("text")?.asString.orEmpty().let { if (role == "assistant") ReasoningText.strip(it) else it }
            if (content.isBlank()) continue
            if (kept.size >= MAXIMUM_EARLIER_MESSAGES || characters + content.length > MAXIMUM_EARLIER_CHARACTERS) break
            val ids = message.getAsJsonArray("attachments")?.map { it.asJsonObject.get("id").asString }.orEmpty()
            kept.addFirst(restore(ChatMessage(role, content), ids)); characters += content.length
        }
        while (kept.isNotEmpty() && kept.first().role != "user") kept.removeFirst()
        return kept.toList()
    }
}
