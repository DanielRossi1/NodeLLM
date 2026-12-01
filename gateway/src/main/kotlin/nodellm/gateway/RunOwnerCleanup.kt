package nodellm.gateway

import com.google.gson.JsonObject

/** What a conversation run is bound to: a chat, or a Work project. [key] is the field a run record stores it under. */
enum class RunOwner(val key: String, val noun: String) { CHAT("chat", "chat"), PROJECT("project", "project") }

/** Deletes an owner (a chat or a Work project) together with the retained conversation runs bound to it. */
fun interface RunOwnerCleanup {
    /** Throws [ChatRunsActive] while a reply of the owner still runs; otherwise purges its runs and then calls [delete]. */
    fun deleteOwner(userId: String, owner: RunOwner, ownerId: String, referencedRuns: Set<String>, delete: () -> Boolean): Boolean
    companion object {
        /** Used when no conversation orchestrator runs on this node: there are no run records to remove. */
        val NONE = RunOwnerCleanup { _, _, _, _, delete -> delete() }
    }
}

/** An owner is not deleted while one of its replies is still running; the owner stops the reply first. */
internal class ChatRunsActive(message: String) : IllegalStateException(message)

/** Removes a chat and its runs, reading the message run IDs before the chat disappears. */
internal fun RunOwnerCleanup.removeChat(storage: UserWorkspace, user: String, chatId: String): Boolean =
    deleteOwner(user, RunOwner.CHAT, chatId, ChatRunReferences.of(storage, user, chatId)) { storage.delete(user, chatId) }

/** Removes a Work project and the runs bound to it; the chats that used the project are kept. */
internal fun RunOwnerCleanup.removeProject(storage: UserWorkspace, user: String, projectId: String): Boolean =
    deleteOwner(user, RunOwner.PROJECT, projectId, emptySet()) { storage.deleteProject(user, projectId) }

/** Run IDs the chat's stored messages point to: the fallback for runs saved before the record named its chat. */
internal object ChatRunReferences {
    fun of(storage: UserWorkspace, user: String, chatId: String): Set<String> {
        val chat = storage.chat(user, chatId) ?: return emptySet()
        val messages = if (chat.get("paged")?.asBoolean == true) pagedMessages(storage, user, chatId)
            else chat.getAsJsonArray("messages")?.map { it.asJsonObject } ?: emptyList()
        return messages.flatMap { row -> listOf("runId", "toolRunId").mapNotNull { key -> row.get(key)?.takeIf { it.isJsonPrimitive }?.asString } }.toSet()
    }
    private fun pagedMessages(storage: UserWorkspace, user: String, chatId: String): List<JsonObject> {
        val rows = mutableListOf<JsonObject>()
        var start: Int? = 0
        while (start != null) {
            val page = storage.rows(user, chatId, start)
            page.getAsJsonArray("messages").mapTo(rows) { it.asJsonObject }
            start = page.get("next")?.takeIf { it.isJsonPrimitive }?.asInt
        }
        return rows
    }
}
