package nodellm.gateway

import com.google.gson.JsonObject
import java.util.UUID

/** Called under the workspace monitor: read a fixed version, publish one atomic new manifest. */
internal class ChatBranches(private val workspace: UserWorkspace, private val archive: PagedChatArchive) {
    fun family(user: String,id: String): List<JsonObject> {
        val current=workspace.chat(user,id) ?: throw IllegalArgumentException("Chat unavailable")
        val family=current.get("familyId")?.asString ?: id
        return workspace.list(user).filter { (it.get("familyId")?.asString ?: it.get("id").asString)==family }
            .sortedBy { it.get("branchCreatedAt")?.asLong ?: it.get("updatedAt").asLong }
    }
    fun fork(user: String,id: String,expected: Long,index: Int,mode: String,text: String?): JsonObject {
        require(workspace.profile(user).get("historyEnabled").asBoolean)
        check(workspace.count(user) < 100) { "The 100-chat/version limit was reached: delete a chat before continuing" }
        val original=archive.header(user,id) ?: throw IllegalArgumentException("Migrate the chat before creating a version")
        if(original.get("version").asLong!=expected) throw ChatVersionConflict()
        val count=original.getAsJsonArray("refs").size();require(index in 0 until count)
        val rows=mutableListOf<JsonObject>();var start=0
        while(start<=index) {
            val page=archive.rows(user,id,start);rows+=page.getAsJsonArray("messages").map { it.asJsonObject }
            start=page.get("next")?.asInt ?: break
        }
        val selected=rows[index]
        val end=when(mode) {
            "edit" -> {
                require(selected.get("type").asString=="user" && text!=null && text.isNotBlank() && text.length<=32000)
                index
            }
            "regenerate" -> {
                require(text==null && selected.get("type").asString=="assistant" && selected.get("complete")?.asBoolean!=false)
                (index-1 downTo 0).firstOrNull { rows[it].get("type").asString=="user" }
                    ?: throw IllegalArgumentException("User message unavailable")
            }
            else -> throw IllegalArgumentException("Invalid action")
        }
        val prefix=rows.take(end+1).map { it.deepCopy().apply { remove("runId");remove("jobId");remove("jobState");remove("imageJob");remove("admissionId");remove("admissionKind") } }
        if(mode=="edit") prefix.last().apply { addProperty("text",text);addProperty("createdAt",System.currentTimeMillis());remove("complete") }
        val metadata=JsonObject().apply {
            addProperty("familyId",original.get("familyId")?.asString ?: id);addProperty("parentId",id)
            original.get("projectId")?.let { add("projectId",it) }
            addProperty("forkIndex",index);addProperty("branchMode",mode)
        }.also { ChatKind.stampSaved(it,original,null,prefix.asSequence()) }
        return archive.create(user,original.get("title").asString,UUID.randomUUID().toString(),prefix,metadata)
    }
}
