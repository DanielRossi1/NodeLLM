package nodellm.gateway

import com.google.gson.JsonObject

/** Every stored message of one owned chat in order: paged archives page by page, legacy chats inline. */
internal object ChatArchiveMessages {
    const val MAXIMUM_MESSAGES = 4096

    /** Throws IllegalArgumentException when the chat is unavailable and IllegalStateException when it is too large or cancelled. */
    fun read(workspace: UserWorkspace, user: String, chat: String, cancelled: () -> Boolean = { false }): List<JsonObject> {
        val header = workspace.chat(user, chat) ?: throw IllegalArgumentException("Conversation unavailable")
        if (!header.has("totalMessages")) return header.getAsJsonArray("messages")?.map { it.asJsonObject } ?: emptyList()
        val result = mutableListOf<JsonObject>(); var start = 0
        while (true) {
            check(!cancelled()) { "Search cancelled" }
            val page = workspace.rows(user, chat, start)
            page.getAsJsonArray("messages").forEach { result += it.asJsonObject }
            start = page.get("next")?.asInt ?: break
            check(result.size <= MAXIMUM_MESSAGES) { "Conversation archive is too large to read" }
        }
        return result
    }
}
