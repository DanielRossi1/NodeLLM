package nodellm.gateway

import com.google.gson.JsonObject
import java.util.UUID

/** One atomic title record per owned chat family; message manifests remain immutable. */
internal class ChatTitles(private val read: (String,String)->JsonObject?,private val write: (String,String,JsonObject)->Unit,
                          private val remove: (String,String)->Unit) {
    private fun family(chat: JsonObject): String = (chat.get("familyId")?.asString ?: chat.get("id").asString).also { UUID.fromString(it) }
    private fun record(user: String,id: String): JsonObject? = read(user,"$id.title")?.also { value -> WorkspaceRecordInvalid.checked {
        HistoryFormat.keys(value,setOf("familyId","title","version"));require(HistoryFormat.uuid(value,"familyId")==id)
        validate(HistoryFormat.text(value,"title",120));HistoryFormat.number(value,"version",1,Long.MAX_VALUE)
    } }
    private fun validate(title: String) {
        require(title.length in 1..120 && title.isNotBlank() && title.none { it<' ' || it=='\u007f' }) { "Invalid title" }
    }
    fun decorate(user: String,chat: JsonObject): JsonObject {
        record(user,family(chat))?.let { title -> chat.addProperty("title",title.get("title").asString);chat.add("titleVersion",title.get("version")) }
        return chat
    }
    fun rename(user: String,chat: JsonObject,expected: Long,title: String): JsonObject {
        require(expected>=0);val normalized=title.trim();validate(normalized);val id=family(chat)
        val old=record(user,id);val version=old?.get("version")?.asLong ?: 0L
        if(version!=expected)throw ChatVersionConflict()
        require(version<Long.MAX_VALUE)
        val updated=JsonObject().apply { addProperty("familyId",id);addProperty("title",normalized);addProperty("version",version+1) }
        write(user,"$id.title",updated)
        return decorate(user,chat)
    }
    companion object {
        const val FALLBACK = "New chat"
        /** A stored title on one line: every run of whitespace or control characters (newlines, tabs, line separators) becomes one space, the result
         *  is trimmed and cut to 120 characters without splitting a surrogate pair. It always passes the rename rule; an empty title is [FALLBACK]. */
        fun sanitize(raw: String): String {
            val line = raw.map { if (Character.isISOControl(it) || Character.isWhitespace(it) || Character.isSpaceChar(it) || it == '\u2028' || it == '\u2029') ' ' else it }
                .joinToString("").replace(Regex(" {2,}"), " ").trim().take(120).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }.trim()
            return line.ifEmpty { FALLBACK }
        }
    }
    fun prune(user: String,deleted: JsonObject?,remaining: List<JsonObject>) {
        if(deleted==null)return;val id=family(deleted)
        if(remaining.none { family(it)==id })remove(user,"$id.title")
    }
}
