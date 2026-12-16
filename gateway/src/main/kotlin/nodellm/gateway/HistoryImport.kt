package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.util.UUID

/** Caller holds the workspace monitor. Validate everything before journalling new immutable records. */
internal class HistoryImport(private val workspace: UserWorkspace,private val archive: PagedChatArchive,
                             private val projects: ProjectCatalog,private val journal: HistoryJournal,
                             private val read: (String,String)->JsonObject?,private val write: (String,String,JsonObject)->Unit) {
    fun restore(user: String,text: String): JsonObject {
        if(!workspace.profile(user).get("historyEnabled").asBoolean)throw HistoryDisabled()
        val data=try { HistoryJson.parse(text).also(HistoryFormat::validate) }
            catch(error: HistoryLimit) { throw error }
            catch(error: Exception) { throw IllegalArgumentException("Invalid history backup",error) }
        val chats=HistoryFormat.rows(data,"chats",100);val projectRows=HistoryFormat.rows(data,"projects",32)
        if(workspace.count(user)+chats.size>100)throw HistoryLimit("Import exceeds the 100-chat/version limit. Delete chats or use a smaller backup.")
        if(projects.count(user)+projectRows.size>32)throw HistoryLimit("Import exceeds the 32-project limit.")
        val chatIds=chats.associate { it.get("id").asString to UUID.randomUUID().toString() }
        val projectIds=projectRows.associate { it.get("id").asString to UUID.randomUUID().toString() }
        val families=chats.map { it.get("familyId").asString }.distinct().associateWith { chatIds[it]?:UUID.randomUUID().toString() }
        val token=journal.begin(user,chatIds.values.toList(),projectIds.values.toList())
        try {
            projectRows.forEach { source ->
                val id=projectIds.getValue(source.get("id").asString);val files=JsonArray()
                HistoryFormat.rows(source,"files",64).forEach { file ->
                    val record="project.$id.file.${UUID.randomUUID()}";write(user,record,file)
                    files.add(JsonObject().apply {
                        add("path",file.get("path"));addProperty("bytes",file.get("content").asString.toByteArray().size)
                        addProperty("version",1);addProperty("record",record);addProperty("createdBy","user");addProperty("updatedBy","user")
                    })
                }
                write(user,"project.$id",JsonObject().apply {
                    addProperty("id",id);add("title",source.get("title"));add("files",files)
                    addProperty("createdAt",System.currentTimeMillis());addProperty("updatedAt",System.currentTimeMillis())
                })
            }
            chats.forEach { source ->
                val id=chatIds.getValue(source.get("id").asString)
                val branch=JsonObject().apply {
                    addProperty("familyId",families.getValue(source.get("familyId").asString))
                    source.get("parentId")?.asString?.let { addProperty("parentId",chatIds.getValue(it)) }
                    listOf("forkIndex","branchMode","contextEdited").forEach { key -> source.get(key)?.let { add(key,it) } }
                    source.get("projectId")?.asString?.let { addProperty("projectId",projectIds.getValue(it)) }
                }.also { ChatKind.stampSaved(it,source,null,HistoryFormat.rows(source,"messages",2048).asSequence()) }
                archive.create(user,source.get("title").asString,id,HistoryFormat.rows(source,"messages",2048),branch)
                val meta=read(user,"$id.meta")?:error("Import metadata unavailable")
                listOf("updatedAt","branchCreatedAt","archived").forEach { meta.add(it,source.get(it)) }
                write(user,"$id.meta",meta)
            }
            if(projectIds.isNotEmpty()) {
                val index=read(user,"projects")?:JsonObject().apply { add("ids",JsonArray()) }
                projectIds.values.forEach { index.getAsJsonArray("ids").add(it) };write(user,"projects",index)
            }
            journal.commit(user,token)
        } catch(error: Exception) { runCatching { journal.failed(user) };throw error }
        return JsonObject().apply {
            addProperty("receipt",token.removePrefix("import."));addProperty("importedChats",chats.size);addProperty("importedProjects",projectRows.size)
            add("chatIds",JsonArray().apply { chatIds.values.forEach(::add) });add("projectIds",JsonArray().apply { projectIds.values.forEach(::add) })
        }
    }
}
