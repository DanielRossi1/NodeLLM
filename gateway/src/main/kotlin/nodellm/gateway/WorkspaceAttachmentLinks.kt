package nodellm.gateway

import com.google.gson.JsonObject

/** Reference discovery uses committed chat records; other users and unfinished uploads stay untouched. */
internal class WorkspaceAttachmentLinks(private val workspace: UserWorkspace,private val store: AttachmentStore?) {
    fun validate(user: String,record: JsonObject) {
        for (id in ids(record)) require(store?.get(user,id)!=null) { "Attachment unavailable for this user" }
    }
    /**
     * Attachments referenced by [chat] that no other chat in [others] keeps. A damaged other chat cannot be proven
     * free of them, so nothing is pending; damage in [chat] itself still fails.
     */
    fun pendingDeletion(user: String,chat: String,others: List<JsonObject>): Set<String> {
        if (store==null) return emptySet()
        val owned=inChat(user,chat)
        if (owned.isEmpty()) return owned
        val retained=try { others.filter { it.get("id").asString!=chat }.flatMap { inChat(user,it.get("id").asString) }.toSet() }
            catch (error: WorkspaceRecordInvalid) { return emptySet() }
        return owned-retained
    }
    fun delete(user: String,ids: Set<String>) {
        ids.forEach { id -> if (store?.get(user,id)!=null) check(store.delete(user,id)) { "Could not delete the chat attachment" } }
    }
    fun inChat(user: String,id: String): Set<String> {
        val meta=workspace.chat(user,id) ?: return emptySet()
        if (meta.get("paged")?.asBoolean!=true) return meta.getAsJsonArray("messages").flatMap { ids(it.asJsonObject) }.toSet()
        // An absent row references no attachment; a damaged row fails the discovery, so its attachments are never deleted.
        return workspace.archivedRows(user,id).filterNotNull().flatMap { ids(it) }.toSet()
    }
    private fun ids(record: JsonObject) = record.getAsJsonArray("attachments")?.map { it.asJsonObject.get("id").asString } ?: emptyList()
}
