package nodellm.gateway

import com.google.gson.*
import java.util.UUID

internal class HistoryLimit(message: String) : RuntimeException(message)
internal class HistoryDisabled : RuntimeException("Enable Save chat history in Profile before importing.")

/** Portable data only: no live identifiers or authority crosses this boundary. */
internal object HistoryFormat {
    const val MAX_BYTES = 16 * 1024 * 1024
    const val MAX_ROWS = 4096
    fun text(data: JsonObject,key: String,max: Int): String {
        val value=data.get(key);require(value!=null&&value.isJsonPrimitive&&value.asJsonPrimitive.isString)
        return value.asString.also { require(it.length<=max) }
    }
    fun number(data: JsonObject,key: String,min: Long,max: Long): Long {
        return WholeNumber.long(data.get(key),key).also { require(it in min..max) }
    }
    fun uuid(data: JsonObject,key: String): String = text(data,key,36).also { require(UUID.fromString(it).toString()==it) }
    fun keys(data: JsonObject,required: Set<String>,optional: Set<String> = emptySet()) {
        require(data.keySet().containsAll(required)&&data.keySet().all { it in required||it in optional })
    }
    fun rows(data: JsonObject,key: String,max: Int): List<JsonObject> {
        val value=data.get(key);require(value!=null&&value.isJsonArray&&value.asJsonArray.size()<=max)
        return value.asJsonArray.map { require(it.isJsonObject);it.asJsonObject }
    }
    fun flag(data: JsonObject,key: String): Boolean = data.get(key).also { require(it!=null&&it.isJsonPrimitive&&it.asJsonPrimitive.isBoolean) }.asBoolean
    fun note(file: JsonObject) = JsonObject().apply { add("name",file.get("name"));add("bytes",file.get("bytes")) }
    fun inert(original: JsonObject): JsonObject = original.deepCopy().apply {
        WorkspaceMessage.validate(this)
        listOf("runId","jobId","jobState","imageJob","admissionId","admissionKind","toolRunId").forEach(::remove)
        if(has("attachments")) {
            val notes=getAsJsonArray("attachmentNotes")?:JsonArray()
            getAsJsonArray("attachments").forEach { notes.add(note(it.asJsonObject)) }
            remove("attachments");add("attachmentNotes",notes)
        }
        if(get("complete")?.asBoolean==false) { addProperty("complete",true);if(get("type").asString=="assistant")addProperty("finishReason","CANCELLED") }
        getAsJsonObject("toolDetails")?.apply {
            addProperty("approval","UNRESOLVED")
            if(get("state").asString in setOf("WAITING_INPUT","WAITING_APPROVAL","QUEUED","RUNNING"))addProperty("state","INTERRUPTED")
        }
        WorkspaceMessage.validate(this)
    }
    fun validate(data: JsonObject) {
        keys(data,setOf("format","version","exportedAt","attachments","chats","projects"))
        require(text(data,"format",32)=="nodellm-history"&&number(data,"version",1,1)==1L&&text(data,"attachments",32)=="notes-only")
        number(data,"exportedAt",1,253402300799999L)
        val projects=rows(data,"projects",32);val projectIds=projects.map { uuid(it,"id") };require(projectIds.distinct().size==projects.size)
        projects.forEach { project ->
            keys(project,setOf("id","title","files"));val title=text(project,"title",100);require(title.isNotBlank()&&title.none { it<' ' })
            val files=rows(project,"files",64);val names=files.map { text(it,"path",160) };require(names.distinct().size==names.size)
            var bytes=0L
            files.forEach { file ->
                keys(file,setOf("path","content"));val path=text(file,"path",160)
                require(path.isNotEmpty()&&path.split('/').all { it.isNotEmpty()&&it !in setOf(".","..") }&&path.none { it<' '||it=='\\'||it==':' })
                require(names.none { it!=path&&(it.startsWith("$path/")||path.startsWith("$it/")) })
                val content=text(file,"content",32768);val size=content.toByteArray().size
                require(size<=32768&&'\u0000' !in content);bytes+=size
            };require(bytes<=262144)
        }
        val chats=rows(data,"chats",100);val ids=chats.map { uuid(it,"id") };require(ids.distinct().size==chats.size)
        if(chats.sumOf { rows(it,"messages",2048).size }>MAX_ROWS)throw HistoryLimit("Backup exceeds 4096 messages. Export one conversation version at a time.")
        chats.forEach { chat ->
            keys(chat,setOf("id","familyId","title","updatedAt","branchCreatedAt","archived","contextEdited","messages"),setOf("parentId","forkIndex","branchMode","projectId","kind",ChatKind.EXPLICIT))
            uuid(chat,"familyId");require(text(chat,"title",120).isNotEmpty()) // Legacy auto-titles can include newlines.
            ChatKind.validate(chat)
            chats.find { it.get("id")==chat.get("familyId") }?.let { require(it.get("familyId")==chat.get("familyId")) }
            number(chat,"updatedAt",1,253402300799999L);number(chat,"branchCreatedAt",1,253402300799999L)
            flag(chat,"archived");flag(chat,"contextEdited");if(chat.has(ChatKind.EXPLICIT))flag(chat,ChatKind.EXPLICIT)
            if(chat.has("projectId"))require(uuid(chat,"projectId") in projectIds)
            if(chat.has("parentId")) {
                val parent=uuid(chat,"parentId");require(parent in ids&&parent!=uuid(chat,"id"))
                require(chats.first { uuid(it,"id")==parent }.get("familyId")==chat.get("familyId"))
                require(chat.has("forkIndex")&&chat.has("branchMode"))
            }
            if(chat.has("forkIndex"))number(chat,"forkIndex",0,2047)
            if(chat.has("branchMode"))require(text(chat,"branchMode",16) in setOf("edit","regenerate"))
            val ancestors=mutableSetOf(uuid(chat,"id"));var parent=chat.get("parentId")?.asString
            while(parent!=null) { require(ancestors.add(parent));parent=chats.first { uuid(it,"id")==parent }.get("parentId")?.asString }
            val members=chats.filter { it.get("familyId")==chat.get("familyId") }
            require(members.all { it.get("projectId")==chat.get("projectId")&&it.get("title")==chat.get("title") })
            val messages=rows(chat,"messages",2048);var bytes=0L
            messages.forEach { row ->
                require(listOf("runId","jobId","jobState","imageJob","admissionId","admissionKind","toolRunId","attachments").none(row::has))
                WorkspaceMessage.validate(row);require(row.get("complete")?.asBoolean!=false)
                row.getAsJsonObject("toolDetails")?.let { require(it.get("approval").asString=="UNRESOLVED"&&it.get("state").asString !in setOf("WAITING_INPUT","WAITING_APPROVAL","QUEUED","RUNNING")) }
                bytes+=row.toString().toByteArray().size
            };require(bytes<=5L shl 20)
        }
    }
}
