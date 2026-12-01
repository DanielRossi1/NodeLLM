package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.File
import java.util.UUID

fun main() {
    val token=UUID.randomUUID().toString()
    fun row()=JsonObject().apply {
        addProperty("type","error");addProperty("text","Admission unconfirmed")
        addProperty("complete",false);addProperty("admissionId",token);addProperty("admissionKind","job")
    }
    WorkspaceMessage.validate(row());WorkspaceMessage.validate(row().apply { addProperty("admissionKind","conversation") })
    for(mutate in listOf<(JsonObject)->Unit>(
        {it.addProperty("type","user")},{it.addProperty("complete",true)},{it.remove("admissionId")},
        {it.remove("admissionKind")},{it.addProperty("admissionKind","shell")},
        {it.addProperty("jobId",token)},{it.addProperty("runId",token)},{it.addProperty("admissionId","1-1-1-1-1")}))
        check(runCatching { WorkspaceMessage.validate(row().apply(mutate)) }.isFailure)
    val root=File("build/admission-recovery/workspace-checks").apply { deleteRecursively();mkdirs() }
    try {
        val store=UserWorkspace(root);val owner="receipt-owner"
        val chat=store.saveChat(owner,null,JsonObject().apply {
            addProperty("title","Receipt");add("messages",JsonArray().apply {
                add(JsonObject().apply { addProperty("type","user");addProperty("text","First") });add(row())
                add(JsonObject().apply { addProperty("type","user");addProperty("text","Next") })
            })
        });val id=chat.get("id").asString
        check(UserWorkspace(root).chat(owner,id)!!.getAsJsonArray("messages")[1].asJsonObject==row())
        val paged=store.migrate(owner,id)
        val fork=store.fork(owner,id,paged.get("version").asLong,2,"edit","Edited")
        val copied=store.rows(owner,fork.get("id").asString,0).getAsJsonArray("messages")
        check(copied.none { it.asJsonObject.has("admissionId") || it.asJsonObject.has("admissionKind") })
        check(store.rows(owner,id,0).getAsJsonArray("messages")[1].asJsonObject==row())
        val inert=HistoryFormat.inert(row());check(!inert.has("admissionId") && !inert.has("admissionKind") && inert.get("complete").asBoolean)
        val export=store.historyRoute(owner,"POST","/api/history/export","{}".toByteArray())!!;check(export.status in 200..299)
        val transfer=JsonInput.objectFrom(export.body.toByteArray()).get("id").asString
        val source=store.historyBackup(owner,transfer)
        check(!source.contains("admissionId") && !source.contains("admissionKind"))
        val portable=HistoryJson.parse(source);HistoryFormat.validate(portable)
        portable.getAsJsonArray("chats")[0].asJsonObject.getAsJsonArray("messages").add(row())
        check(runCatching { HistoryFormat.validate(portable) }.isFailure)
    } finally { root.deleteRecursively() }
    println("Admission workspace passed: strict inert metadata, legacy/paged persistence, branches and backups strip correlation, untrusted imports cannot reactivate requests")
}
