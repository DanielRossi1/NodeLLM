package nodellm.gateway

import com.google.gson.JsonObject

/** What a conversation run is bound to: a chat, or a Work project. [key] is the field a run record stores it under. */
enum class RunOwner(val key: String, val noun: String) { CHAT("chat", "chat"), PROJECT("project", "project") }

/** Deletes an owner (a chat or a Work project) together with the retained conversation runs bound to it. */
fun interface RunOwnerCleanup {
    /**
     * Throws [ChatRunsActive] while a reply of the owner still runs; otherwise calls [precheck] (it throws to refuse), purges
     * the owner's runs and then calls [delete]. [precheck] runs before any purge, so a refused owner keeps its replies.
     */
    fun deleteOwner(userId: String, owner: RunOwner, ownerId: String, referencedRuns: Set<String>, precheck: () -> Unit, delete: () -> Boolean): Boolean
    /** Throws [ChatRunsActive] while a reply of the owner still runs; changes nothing. Without runs there is nothing to refuse. */
    fun requireIdle(userId: String, owner: RunOwner, ownerId: String, referencedRuns: Set<String>) {}
    companion object {
        /** Used when no conversation orchestrator runs on this node: there are no run records to remove. */
        val NONE = RunOwnerCleanup { _, _, _, _, precheck, delete -> precheck(); delete() }
    }
}

/** An owner is not deleted while one of its replies is still running; the owner stops the reply first. */
internal class ChatRunsActive(message: String) : IllegalStateException(message)

/** Removes a chat and its runs, reading the message run IDs before the chat disappears. */
internal fun RunOwnerCleanup.removeChat(storage: UserWorkspace, user: String, chatId: String): Boolean {
    // Refused before the runs are purged: a refused chat keeps its replies. The precheck runs inside the owner's cleanup section.
    return deleteOwner(user, RunOwner.CHAT, chatId, ChatRunReferences.of(storage, user, chatId), precheck = { storage.requireDeletable(user, chatId) }) { storage.delete(user, chatId) }
}

/**
 * Removes the chats of one family. Every member is checked (deletable and idle) before the first one is deleted, so a refused
 * family removes nothing; a reply that starts between that check and a member's own delete is refused by that member.
 */
internal fun RunOwnerCleanup.removeChats(storage: UserWorkspace, user: String, chatIds: List<String>) {
    chatIds.forEach { chatId ->
        storage.requireDeletable(user, chatId)
        requireIdle(user, RunOwner.CHAT, chatId, ChatRunReferences.of(storage, user, chatId))
    }
    chatIds.forEach { chatId -> check(removeChat(storage, user, chatId)) }
}

/** Removes a Work project and the runs bound to it; the chats that used the project are kept. */
internal fun RunOwnerCleanup.removeProject(storage: UserWorkspace, user: String, projectId: String): Boolean =
    deleteOwner(user, RunOwner.PROJECT, projectId, emptySet(), precheck = {}) { storage.deleteProject(user, projectId) }

/** Run IDs the chat's stored messages point to: the fallback for runs saved before the record named its chat. */
internal object ChatRunReferences {
    fun of(storage: UserWorkspace, user: String, chatId: String): Set<String> {
        // A damaged header has no readable references; runs bound to the chat id are still removed by the owner.
        val chat = storage.readableChat(user, chatId) ?: return emptySet()
        // An absent archived row carries no run id and is skipped; a damaged one fails the delete.
        val messages = if (chat.get("paged")?.asBoolean == true) storage.archivedRows(user, chatId).filterNotNull()
            else chat.getAsJsonArray("messages")?.map { it.asJsonObject } ?: emptyList()
        return messages.flatMap { row -> listOf("runId", "toolRunId").mapNotNull { key -> row.get(key)?.takeIf { it.isJsonPrimitive }?.asString } }.toSet()
    }
}
