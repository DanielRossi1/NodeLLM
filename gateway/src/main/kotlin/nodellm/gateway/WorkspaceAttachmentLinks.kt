package nodellm.gateway

import com.google.gson.JsonObject

/** Reference discovery uses committed chat records; other users and unfinished uploads stay untouched. */
internal class WorkspaceAttachmentLinks(private val workspace: UserWorkspace,private val store: AttachmentStore?) {
    fun validate(user: String,record: JsonObject) {
        for (id in ids(record)) require(store?.get(user,id)!=null) { "Attachment unavailable for this user" }
    }
    fun pendingDeletion(user: String,chat: String): Set<String> {
        if (store==null) return emptySet()
        val owned=inChat(user,chat)
        if (owned.isEmpty()) return owned
        val retained=workspace.list(user).filter { it.get("id").asString!=chat }.flatMap { inChat(user,it.get("id").asString) }.toSet()
        return owned-retained
    }
    fun delete(user: String,ids: Set<String>) {
        ids.forEach { id -> if (store?.get(user,id)!=null) check(store.delete(user,id)) { "Could not delete the chat attachment" } }
    }
    private fun inChat(user: String,id: String): Set<String> {
        val meta=workspace.chat(user,id) ?: return emptySet()
        if (meta.get("paged")?.asBoolean!=true) return meta.getAsJsonArray("messages").flatMap { ids(it.asJsonObject) }.toSet()
        val found=mutableSetOf<String>();var start=0
        do {
            val page=workspace.rows(user,id,start);page.getAsJsonArray("messages").forEach { found+=ids(it.asJsonObject) }
            start=page.get("next")?.asInt ?: -1
        } while(start>=0)
        return found
    }
    private fun ids(record: JsonObject) = record.getAsJsonArray("attachments")?.map { it.asJsonObject.get("id").asString } ?: emptyList()
}
