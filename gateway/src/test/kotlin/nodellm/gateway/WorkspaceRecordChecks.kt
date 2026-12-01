package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import java.io.File

fun main() {
    val root=File("build/ui-attachments/record-tests").apply { deleteRecursively();mkdirs() }
    val store=AttachmentStore(root.resolve("files"))
    val workspace=UserWorkspace(root.resolve("chats"),store)
    val service=Attachments(store,executor={ it.run() })
    val file=store.create("anna","note.txt",3,null)
    store.append("anna",file.id,0,"abc".toByteArray());service.complete("anna",file.id)
    fun row()=JsonObject().apply {
        addProperty("type","user");addProperty("text","Documento")
        addProperty("createdAt",1791939000000L)
        add("attachments",JsonArray().apply { add(JsonObject().apply { addProperty("id",file.id);addProperty("name","note.txt");addProperty("bytes",3) }) })
    }
    WorkspaceMessage.validate(row())
    val legacy=row().apply { remove("createdAt");remove("attachments") };WorkspaceMessage.validate(legacy)
    for (bad in listOf(JsonPrimitive("yesterday"),JsonPrimitive(-1),JsonPrimitive(0),JsonPrimitive(1.2),JsonPrimitive(253402300800000L)))
        check(runCatching { WorkspaceMessage.validate(row().apply { add("createdAt",bad) }) }.isFailure)
    val data=JsonObject().apply { addProperty("title","Shared file");add("messages",JsonArray().apply { add(row()) }) }
    val first=workspace.saveChat("anna",null,data).get("id").asString
    var second=workspace.createPaged("anna","Second reference");val id=second.get("id").asString
    second=workspace.appendRows("anna",id,second.get("version").asLong,listOf(row()))
    check(runCatching { workspace.saveChat("bruno",null,data) }.isFailure)
    val restored=UserWorkspace(root.resolve("chats"),store)
    val branch=restored.fork("anna",id,second.get("version").asLong,0,"edit","Documento modificato").get("id").asString
    check(restored.rows("anna",id,0).getAsJsonArray("messages")[0].asJsonObject.get("createdAt").asLong==1791939000000L)
    restored.delete("anna",first);check(store.get("anna",file.id)!=null)
    restored.delete("anna",id);check(store.get("anna",file.id)!=null)
    restored.delete("anna",branch);check(store.get("anna",file.id)==null)
    val cancelled=store.create("anna","cancel.txt",3,null)
    store.append("anna",cancelled.id,0,"abc".toByteArray());store.update("anna",cancelled.id) { it.copy(state="PREPARING") }
    check(store.delete("anna",cancelled.id))
    check(runCatching { store.writePrepared("anna",cancelled.id,"late result") }.isFailure)
    check(!store.prepared("anna",cancelled.id).parentFile.exists())
    root.deleteRecursively()
    println("Workspace record checks passed: valid persisted timestamps, legacy absence, isolated/shared attachment references, no resurrection after cancellation")
}
