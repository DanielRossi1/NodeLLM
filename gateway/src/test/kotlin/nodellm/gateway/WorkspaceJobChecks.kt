package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.File
import java.util.UUID

/** Archived job IDs are display references, never new admissions or ownership capabilities. */
fun main() {
    val id=UUID.randomUUID().toString()
    fun row()=JsonObject().apply {
        addProperty("type","assistant");addProperty("text","Partial 🚀")
        addProperty("complete",false);addProperty("outputStarted",true)
        addProperty("jobId",id);addProperty("jobState","RUNNING");addProperty("createdAt",2000)
    }
    for(state in listOf("QUEUED","RUNNING","COMPLETED","FAILED","CANCELLED","INTERRUPTED"))
        WorkspaceMessage.validate(row().apply { addProperty("jobState",state) })
    WorkspaceMessage.validate(row().apply { addProperty("type","error");addProperty("jobState","INTERRUPTED") })
    val mutations=listOf<(JsonObject)->Unit>(
        {it.addProperty("type","user")},{it.addProperty("type","tool")},
        {it.addProperty("runId",id)},{it.addProperty("jobId",false)},
        {it.addProperty("jobId","1-1-1-1-1")},{it.addProperty("jobId","../../foreign")},
        {it.addProperty("jobState","WAITING_APPROVAL")},{it.addProperty("jobState",true)},
        {it.remove("jobId")},{it.addProperty("submit",true)}
    )
    mutations.forEach { mutate->check(runCatching { WorkspaceMessage.validate(row().apply(mutate)) }.isFailure) }
    val root=File("build/job-recovery/workspace-test").apply { deleteRecursively();mkdirs() }
    val workspace=UserWorkspace(root)
    val chat=workspace.saveChat("anna",null,JsonObject().apply {
        addProperty("title","Recovery");add("messages",JsonArray().apply {
            add(JsonObject().apply { addProperty("type","user");addProperty("text","First") })
            add(row());add(JsonObject().apply { addProperty("type","user");addProperty("text","Next") })
        })
    });val chatId=chat.get("id").asString
    check(UserWorkspace(root).chat("anna",chatId)!!.getAsJsonArray("messages")[1].asJsonObject==row())
    check(workspace.chat("bruno",chatId)==null)
    val paged=workspace.migrate("anna",chatId)
    check(UserWorkspace(root).rows("anna",chatId,0).getAsJsonArray("messages")[1].asJsonObject==row())
    check(runCatching { workspace.rows("bruno",chatId,0) }.isFailure)
    val fork=workspace.fork("anna",chatId,paged.get("version").asLong,2,"edit","New next")
    val branchRows=workspace.rows("anna",fork.get("id").asString,0).getAsJsonArray("messages")
    check(branchRows.none { it.asJsonObject.has("jobId") || it.asJsonObject.has("jobState") || it.asJsonObject.has("runId") })
    check(workspace.rows("anna",chatId,0).getAsJsonArray("messages")[1].asJsonObject==row())
    root.deleteRecursively()
    println("Workspace job checks passed: strict UUID/type/state metadata, legacy and paged restart, owner isolation, branch strips IDs without changing the original")
}
