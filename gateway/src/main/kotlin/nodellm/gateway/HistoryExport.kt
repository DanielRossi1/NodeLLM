package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/** Called under the workspace lock: one consistent, bounded transcript snapshot. */
internal class HistoryExport(private val workspace: UserWorkspace,private val projects: ProjectCatalog) {
    fun snapshot(user: String,family: String?,versionOnly: Boolean): String {
        val all=workspace.list(user)
        val chats=if(family==null)all else {
            val selected=all.find { it.get("id").asString==family } ?: throw NoSuchElementException("Chat unavailable")
            val key=selected.get("familyId")?:selected.get("id")
            if(versionOnly)listOf(selected) else all.filter { (it.get("familyId")?:it.get("id"))==key }
        }
        val result=JsonObject().apply {
            addProperty("format","nodellm-history");addProperty("version",1);addProperty("exportedAt",System.currentTimeMillis())
            addProperty("attachments","notes-only");add("chats",JsonArray());add("projects",JsonArray())
        }
        var bytes=1024L
        var count=0
        fun message() { if(++count>HistoryFormat.MAX_ROWS)throw HistoryLimit("Backup exceeds 4096 messages. Export one conversation version at a time.") }
        fun budget(value: JsonObject) { bytes+=value.toString().toByteArray().size+1;if(bytes>HistoryFormat.MAX_BYTES)throw HistoryLimit("Backup exceeds 16 MiB. Export a single conversation instead.") }
        for(header in chats) {
            val id=header.get("id").asString;val chat=workspace.chat(user,id) ?: error("Chat unavailable")
            val portable=JsonObject().apply {
                listOf("id","title","updatedAt","forkIndex","branchMode","projectId","kind").forEach { key -> chat.get(key)?.let { add(key,it) } }
                if(workspace.kindChosen(user,id)) addProperty(ChatKind.EXPLICIT,true)
                add("familyId",chat.get("familyId")?:chat.get("id"))
                chat.get("parentId")?.takeIf { parent -> chats.any { it.get("id")==parent } }?.let { add("parentId",it) }
                add("branchCreatedAt",chat.get("branchCreatedAt")?:chat.get("updatedAt"))
                addProperty("archived",chat.get("archived")?.asBoolean?:false);addProperty("contextEdited",chat.get("contextEdited")?.asBoolean?:false)
            }
            val rows=JsonArray()
            if(chat.get("paged")?.asBoolean==true) {
                var start=0
                do { val page=workspace.rows(user,id,start);page.getAsJsonArray("messages").forEach { message();val row=HistoryFormat.inert(it.asJsonObject);budget(row);rows.add(row) };start=page.get("next")?.asInt?:-1 }while(start>=0)
            } else chat.getAsJsonArray("messages").forEach { message();val row=HistoryFormat.inert(it.asJsonObject);budget(row);rows.add(row) }
            budget(portable);portable.add("messages",rows);result.getAsJsonArray("chats").add(portable)
        }
        chats.mapNotNull { it.get("projectId")?.asString }.distinct().forEach { id ->
            val project=projects.get(user,id);val files=JsonArray()
            project.getAsJsonArray("files").forEach { entry ->
                val data=projects.files.get(user,id,entry.asJsonObject.get("path").asString)
                files.add(JsonObject().apply { add("path",data.get("path"));add("content",data.get("content")) })
            }
            val portable=JsonObject().apply { addProperty("id",id);add("title",project.get("title"));add("files",files) }
            budget(portable);result.getAsJsonArray("projects").add(portable)
        }
        HistoryFormat.validate(result)
        return result.toString().also { if(it.toByteArray().size>HistoryFormat.MAX_BYTES)throw HistoryLimit("Backup exceeds 16 MiB. Export a single conversation instead.") }
    }
}
