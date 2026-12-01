package nodellm.gateway

import com.google.gson.JsonObject
import nodellm.core.*
import java.io.File

fun main() {
    val root = File("build/rolling-work/archive-tests").apply { deleteRecursively(); mkdirs() }
    val storage = UserWorkspace(root)
    val user = "archive-user"; val other = "other-user"
    fun row(text: String) = JsonObject().apply { addProperty("type","user");addProperty("text",text) }
    var meta = storage.createPaged(user,"Long chat"); val id=meta.get("id").asString
    for (i in 0 until 140) meta=storage.appendRows(user,id,meta.get("version").asLong,listOf(row("Message $i 🚀")))
    check(meta.get("totalMessages").asInt==140 && storage.list(user).single().get("id").asString==id)
    check(storage.chat(other,id)==null && runCatching { storage.rows(other,id,0) }.isFailure)
    val restored=UserWorkspace(root);var start=0;val messages=mutableListOf<JsonObject>()
    do { val page=restored.rows(user,id,start);messages+=page.getAsJsonArray("messages").map { it.asJsonObject };start=page.get("next")?.asInt?:-1 } while(start>=0)
    check(messages.size==140 && messages.last().get("text").asString=="Message 139 🚀")
    check(runCatching { restored.patchRow(user,id,1,0,0,"wrong",JsonObject()) }.exceptionOrNull() is ChatVersionConflict)
    meta=restored.patchRow(user,id,meta.get("version").asLong,139,0,"Updated 🚀",JsonObject())
    check(restored.rows(user,id,139).getAsJsonArray("messages")[0].asJsonObject.get("text").asString=="Updated 🚀")
    val legacy=JsonObject().apply { addProperty("title","Old");add("messages",com.google.gson.JsonArray().apply { add(row("Legacy")) }) }
    val old=restored.saveChat(user,null,legacy);val oldId=old.get("id").asString
    val migrated=restored.migrate(user,oldId)
    check(migrated.get("paged").asBoolean && restored.rows(user,oldId,0).getAsJsonArray("messages").size()==1)
    check(restored.list(user).size==2)
    restored.archive(user,id,true);check(restored.chat(user,id)!!.get("archived").asBoolean)
    check(restored.delete(user,id) && restored.chat(user,id)==null && restored.list(user).size==1)
    val memory=mutableMapOf<String,JsonObject>();var failCommit=false
    val archive=PagedChatArchive({ _,name -> memory[name]?.deepCopy() },{ _,name,value ->
        if(failCommit && name.endsWith(".meta")) error("Storage failed") else memory[name]=value.deepCopy()
    },{ _,name -> memory.remove(name);Unit },{ System.currentTimeMillis() })
    val header=archive.create("u","Atomic");val atomicId=header.get("id").asString
    val version=archive.append("u",atomicId,header.get("version").asLong,listOf(row("Original"))).get("version").asLong
    failCommit=true
    check(runCatching { archive.patch("u",atomicId,version,0,0,"Lost",JsonObject()) }.isFailure)
    check(archive.rows("u",atomicId,0).getAsJsonArray("messages")[0].asJsonObject.get("text").asString=="Original")
    check(memory.keys.count { it.contains(".record.") }==1)
    println("Paged chat checks passed: 140 messages, restart/pages/isolation, optimistic conflict, legacy migration, archive/delete, failed manifest retains original")
}
