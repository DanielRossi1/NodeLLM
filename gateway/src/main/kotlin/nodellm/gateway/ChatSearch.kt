package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
private val SNAPSHOT = Regex("[a-f0-9]{64}")

private val MARKS = Regex("\\p{M}")

internal class ChatSearchChanged : RuntimeException()

/** Literal owner-scoped search. At most four archive pages (64 rows/2 MiB) per request. */
internal class ChatSearch(private val storage: UserWorkspace) {
    fun search(user: String,query: String,archived: Boolean,cursor: JsonObject?): Map<String,Any?> {
        val needle=fold(query);require(needle.length in 2..120)
        fun headers()=storage.list(user).distinctBy { it.get("familyId")?.asString ?: it.get("id").asString }
            .filter { it.get("archived").asBoolean==archived }
        val chats=headers()
        fun stamp(items: List<JsonObject>): String {
            val snapshot=JsonArray().apply { add(user);add(needle);add(archived)
                items.forEach { item->add(JsonArray().apply {
                    for(key in listOf("id","title","familyId","version","updatedAt","totalMessages"))add(item.get(key))
                }) }
            }
            return MessageDigest.getInstance("SHA-256").digest(snapshot.toString().toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
        }
        val snapshot=stamp(chats);var index=0;var row=0
        if(cursor!=null) {
            val fields=JsonFields(cursor.toString().toByteArray(),setOf("snapshot","index","row"))
            require(fields.string("snapshot",64).matches(SNAPSHOT))
            if(fields.string("snapshot",64)!=snapshot)throw ChatSearchChanged()
            index=fields.int("index");row=fields.int("row")
            require(index in 0..chats.size && row in 0..2048 && (index<chats.size || row==0))
        }
        val matches=mutableListOf<String>();var pages=0
        while(index<chats.size && pages<4) {
            val header=chats[index];val id=header.get("id").asString
            if(fold(header.get("title").asString).contains(needle)) { matches+=id;index++;row=0;continue }
            val paged=header.get("paged")?.asBoolean==true
            pages++
            // A damaged chat (unreadable or invalid rows) is skipped, so one bad record never fails the whole search.
            val data=try { if(paged)storage.rows(user,id,row) else {
                val legacy=storage.chat(user,id) ?: throw ChatSearchChanged()
                val messages=legacy.getAsJsonArray("messages");require(row<=messages.size())
                JsonObject().apply { add("messages",JsonArray().apply { messages.drop(row).take(16).forEach(::add) })
                    if(row+16<messages.size())addProperty("next",row+16) }
            } } catch(_: WorkspaceRecordInvalid) { null }
            if(data==null) { index++;row=0;continue }
            if(paged && data.get("version")!=header.get("version"))throw ChatSearchChanged()
            val found=data.getAsJsonArray("messages").any { fold(it.asJsonObject.get("text").asString).contains(needle) }
            if(found)matches+=id
            if(found || !data.has("next")) { index++;row=0 } else row=data.get("next").asInt
        }
        if(stamp(headers())!=snapshot)throw ChatSearchChanged()
        val next=if(index<chats.size)JsonObject().apply { addProperty("snapshot",snapshot);addProperty("index",index);addProperty("row",row) } else null
        return mapOf("matches" to matches,"next" to next,"scannedChats" to index,"totalChats" to chats.size)
    }
    private fun fold(value: String)=Normalizer.normalize(value,Normalizer.Form.NFKD)
        .replace(MARKS,"").lowercase(Locale.ROOT).trim()
}
