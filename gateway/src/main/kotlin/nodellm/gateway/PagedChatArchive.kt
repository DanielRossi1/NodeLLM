package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.util.UUID

/** Immutable message files are committed by an atomic manifest; failed commits retain old data. */
internal class PagedChatArchive(private val read: (String,String)->JsonObject?, private val write: (String,String,JsonObject)->Unit,
                                private val remove: (String,String)->Unit, private val timestamp: (String)->Long,
                                private val validateLinks: (String,JsonObject)->Unit = { _,_ -> }) {
    private val maximumBytes = 5L shl 20
    fun header(user: String,id: String): JsonObject? {
        UUID.fromString(id)
        return read(user,"$id.meta")?.also { WorkspaceRecordInvalid.checked { WorkspaceSummary.manifest(id,it) } }?.let { ensureKind(user,id,it) }
    }
    /** A header whose derived kind predates the current rule derives it again from the archived rows once, then keeps the stamp. */
    private fun ensureKind(user: String,id: String,meta: JsonObject): JsonObject {
        var complete = true
        // Rows that are missing (an interrupted delete, a damaged record) leave the header as stored; the next read tries again.
        val derived = ChatKind.refreshed(meta) { archivedRows(user,meta).also { complete = it != null }.orEmpty().asSequence() } ?: return meta
        if (!complete) return meta
        // Best effort on the read path: a failed write must not break listing, and the derived copy is still returned.
        runCatching { write(user,"$id.meta",derived) }
        return derived
    }
    private fun archivedRows(user: String,meta: JsonObject): List<JsonObject>? =
        meta.getAsJsonArray("refs").map { read(user,it.asString) ?: return null }
    fun view(meta: JsonObject): JsonObject = meta.deepCopy().apply {
        addProperty("paged",true); addProperty("totalMessages",getAsJsonArray("refs").size()); remove("refs"); remove("sizes"); remove(ChatKind.DERIVED); remove(ChatKind.EXPLICIT); remove(ChatKind.RULE)
    }
    fun create(user: String,title: String, id: String = UUID.randomUUID().toString(), initial: List<JsonObject> = emptyList(),
               branch: JsonObject = JsonObject()): JsonObject {
        UUID.fromString(id); require(title.length in 1..120 && header(user,id) == null)
        val meta = JsonObject().apply { addProperty("id",id); addProperty("title",title); addProperty("updatedAt",System.currentTimeMillis())
            addProperty("branchCreatedAt",timestamp(user));addProperty("archived",false); addProperty("version",0); add("refs",JsonArray()); add("sizes",JsonArray())
            branch.entrySet().forEach { add(it.key,it.value) }
            if (!has("kind")) ChatKind.stamp(this,ChatKind.TEXT,explicit=false) }
        return commit(user,meta,0,initial,append=true)
    }
    fun rows(user: String,id: String,start: Int): JsonObject {
        val meta = header(user,id) ?: throw IllegalArgumentException("Chat unavailable")
        val refs = meta.getAsJsonArray("refs"); require(start in 0..refs.size())
        val result = JsonArray(); var index = start; var bytes = 0
        while (index < refs.size() && result.size() < 16) {
            val row = archived(user,refs[index].asString); val length = row.toString().toByteArray().size
            if (result.size() > 0 && bytes+length > 524_000) break
            result.add(row); bytes += length; index++
        }
        return JsonObject().apply { add("messages",result); addProperty("version",integer(meta,"version")); addProperty("start",start)
            if (index < refs.size()) addProperty("next",index) }
    }
    fun append(user: String,id: String,expected: Long,messages: List<JsonObject>): JsonObject {
        require(messages.size in 1..16)
        return commit(user,header(user,id) ?: throw IllegalArgumentException("Chat unavailable"),expected,messages,append=true)
    }
    fun patch(user: String,id: String,expected: Long,index: Int,offset: Int,text: String,changes: JsonObject): JsonObject {
        val meta = header(user,id) ?: throw IllegalArgumentException("Chat unavailable")
        val refs = meta.getAsJsonArray("refs"); require(index in 0 until refs.size())
        val row = archived(user,refs[index].asString)
        require(changes.keySet().all { it in WorkspaceMessage.fields && it != "text" })
        val old = row.get("text").asString; require(offset in 0..old.length)
        row.addProperty("text",old.take(offset)+text); changes.entrySet().forEach { if (it.value.isJsonNull) row.remove(it.key) else row.add(it.key,it.value) }
        return commit(user,meta,expected,listOf(row),append=false,index=index)
    }
    private fun commit(user: String,original: JsonObject,expected: Long,messages: List<JsonObject>,append: Boolean,index: Int = 0): JsonObject {
        if (integer(original,"version") != expected) throw ChatVersionConflict()
        val meta = original.deepCopy(); val id = meta.get("id").asString
        val refs = meta.getAsJsonArray("refs"); val sizes = meta.getAsJsonArray("sizes")
        require(refs.size()+(if (append) messages.size else 0) <= 2048) { "The chat reached the 2048-message limit" }
        val created = mutableListOf<String>(); val obsolete = mutableListOf<String>()
        try {
            for ((position,message) in messages.withIndex()) {
                WorkspaceMessage.validate(message); validateLinks(user,message);val size = message.toString().toByteArray().size
                val key = "$id.record.${UUID.randomUUID()}"; created.add(key); write(user,key,message)
                if (append) { refs.add(key); sizes.add(size) }
                else { val at = index+position; obsolete.add(refs[at].asString); refs.set(at,com.google.gson.JsonPrimitive(key)); sizes.set(at,com.google.gson.JsonPrimitive(size)) }
            }
            require(sizes.sumOf { it.asLong } <= maximumBytes) { "The chat reached the 5 MiB limit" }
            if (!ChatKind.explicit(meta)) meta.addProperty("kind",ChatKind.grow(meta.get("kind")?.asString,messages.asSequence()))
            meta.addProperty("version",expected+1); meta.addProperty("updatedAt",timestamp(user)); meta.addProperty("archived",false)
            write(user,"$id.meta",meta)
        } catch (error: Exception) { created.forEach { runCatching { remove(user,it) } }; throw error }
        obsolete.forEach { runCatching { remove(user,it) } }; return view(meta)
    }
    /** Remove one complete exchange; manifest commit precedes unlinking obsolete records. */
    fun removeExchange(user: String,id: String,expected: Long,index: Int): JsonObject {
        val meta = header(user,id) ?: throw IllegalArgumentException("Chat unavailable")
        if (integer(meta,"version") != expected) throw ChatVersionConflict()
        val refs = meta.getAsJsonArray("refs"); val sizes = meta.getAsJsonArray("sizes")
        require(index in 0 until refs.size())
        fun type(at: Int) = archived(user,refs[at].asString).get("type").asString
        require(type(index) in setOf("user","assistant"))
        var start = index; while (start > 0 && type(start) != "user") start--
        if (type(start) != "user") start = index
        var end = index+1; while (end < refs.size() && type(end) != "user") end++
        val obsolete = (start until end).map { refs[it].asString }
        repeat(end-start) { refs.remove(start); sizes.remove(start) }
        meta.addProperty("version",expected+1); meta.addProperty("updatedAt",timestamp(user)); meta.addProperty("contextEdited",true)
        write(user,"$id.meta",meta)
        obsolete.forEach { runCatching { remove(user,it) } }; return view(meta)
    }
    fun detach(user: String,id: String,expected: Long): JsonObject {
        val meta = header(user,id) ?: throw IllegalArgumentException("Chat unavailable")
        if (integer(meta,"version") != expected) throw ChatVersionConflict()
        if (meta.get("contextEdited")?.asBoolean==true) return view(meta)
        meta.addProperty("version",expected+1);meta.addProperty("updatedAt",timestamp(user));meta.addProperty("contextEdited",true)
        write(user,"$id.meta",meta);return view(meta)
    }
    fun archive(user: String,id: String,archived: Boolean,expected: Long? = null): JsonObject {
        val meta = header(user,id) ?: throw IllegalArgumentException("Chat unavailable")
        val version = integer(meta,"version")
        if (expected != null && version != expected) throw ChatVersionConflict()
        meta.addProperty("archived",archived); meta.addProperty("version",version+1); write(user,"$id.meta",meta); return view(meta)
    }
    /** The header goes first: once it is gone the chat is gone, and rows left behind by an interrupted delete are unreachable. */
    fun delete(user: String,id: String) {
        val meta = header(user,id) ?: return
        remove(user,"$id.meta"); meta.getAsJsonArray("refs").forEach { remove(user,it.asString) }
    }
    /** Every archived row in order: an absent row is null (it carries no run id); a damaged row fails the call. */
    fun allRows(user: String,id: String): List<JsonObject?> {
        val meta = header(user,id) ?: return emptyList()
        return meta.getAsJsonArray("refs").map { checkedRow(user,it.asString) }
    }
    /** An archived row that must exist and pass validation: a missing or invalid row is a damaged record, never a client error. */
    private fun archived(user: String,key: String): JsonObject = checkedRow(user,key) ?: throw WorkspaceRecordInvalid("Archived message is missing from this chat")
    private fun checkedRow(user: String,key: String): JsonObject? = read(user,key)?.also { WorkspaceRecordInvalid.checked { WorkspaceMessage.validate(it) } }
    /** Stored metadata only: a damaged number is a record failure (503), not a client error. */
    private fun integer(data: JsonObject,key: String): Long = try { WholeNumber.long(data.get(key),key) }
        catch (error: InvalidField) { throw WorkspaceRecordInvalid(cause = error) }
}
internal class ChatVersionConflict : IllegalStateException("The chat has changed. Reopen it before continuing.")
