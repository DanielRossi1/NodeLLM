package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import nodellm.core.Identity
import nodellm.core.Role
import java.io.File
import java.util.UUID

fun main() {
    val root=File("build/chat-actions/workspace-test").apply { deleteRecursively();mkdirs() }
    val storage=UserWorkspace(root);val user="branch-user"
    fun row(type: String,text: String)=JsonObject().apply { addProperty("type",type);addProperty("text",text) }
    val old=storage.saveChat(user,null,JsonObject().apply {
        addProperty("title","Versions");add("messages",JsonArray().apply {
            add(row("user","Name Iris"));add(row("assistant","Iris").apply { addProperty("runId",UUID.randomUUID().toString());addProperty("complete",true) })
            add(row("user","Compute 7+1"));add(row("tool","8"));add(row("assistant","8"))
        })
    });val id=old.get("id").asString
    val original=storage.migrate(user,id);val version=original.get("version").asLong
    val regenerated=storage.fork(user,id,version,4,"regenerate",null);val regenId=regenerated.get("id").asString
    val regeneratedRows=storage.rows(user,regenId,0).getAsJsonArray("messages")
    check(regeneratedRows.size()==3 && regeneratedRows.last().asJsonObject.get("text").asString=="Compute 7+1")
    check(regeneratedRows.none { it.asJsonObject.has("runId") || it.asJsonObject.has("createdAt") })
    check(storage.chat(user,id)==original && storage.rows(user,id,0).getAsJsonArray("messages").size()==5)
    val edited=storage.fork(user,id,version,2,"edit","Compute 9+1 🚀");val editId=edited.get("id").asString
    check(storage.rows(user,editId,0).getAsJsonArray("messages").last().asJsonObject.get("text").asString=="Compute 9+1 🚀")
    val restored=UserWorkspace(root)
    check(restored.family(user,editId).size==3 && restored.family(user,editId).all { it.get("id").asString in setOf(id,regenId,editId) })
    check(runCatching { storage.fork("other",id,version,2,"edit","Bad") }.isFailure)
    check(runCatching { storage.fork(user,id,version+1,2,"edit","Bad") }.exceptionOrNull() is ChatVersionConflict)
    check(runCatching { storage.fork(user,id,version,3,"regenerate",null) }.isFailure)
    check(runCatching { storage.fork(user,id,version,2,"edit","") }.isFailure)
    check(runCatching { storage.fork(user,id,version,2,"edit","x".repeat(32001)) }.isFailure)
    val routes=WorkspaceRoutes(storage);val identity=Identity(user,"key",Role.USER,setOf("inference:submit","jobs:read","jobs:cancel"))
    fun request(path: String,method: String="GET",body: String="")=routes.handle(identity,method,"/api/chats/$id/$path","application/json",body.toByteArray())!!
    check(request("branches").status==200)
    check(request("fork","POST","""{"expectedVersion":2,"index":2,"mode":"edit","text":"x"}""").status==409)
    check(request("fork","POST","""{"expectedVersion":1,"index":2.5,"mode":"edit","text":"x"}""").status==400)
    check(routes.handle(Identity("other","key",Role.USER,setOf("inference:submit","jobs:read","jobs:cancel")),"GET","/api/chats/$id/branches",null,byteArrayOf())!!.status==404)
    restored.archiveFamily(user,editId,true);check(restored.family(user,id).all { it.get("archived").asBoolean })
    restored.delete(user,id);check(restored.family(user,editId).size==2)
    restored.deleteFamily(user,editId);check(restored.list(user).isEmpty())
    for(i in 0 until 100) storage.createPaged(user,"Quota $i")
    check(storage.list(user).size==100 && runCatching { storage.fork(user,id,version,2,"edit","Blocked") }.isFailure)
    val memory=mutableMapOf<String,JsonObject>();var fail=false
    val archive=PagedChatArchive({ _,name->memory[name]?.deepCopy() },{ _,name,value->
        if(fail && name.endsWith(".meta")) error("Manifest failed") else memory[name]=value.deepCopy()
    },{ _,name->memory.remove(name);Unit },{ System.currentTimeMillis() })
    archive.create(user,"Original",initial=listOf(row("user","Keep")))
    val before=memory.mapValues { it.value.deepCopy() };fail=true
    check(runCatching { archive.create(user,"Fork",initial=listOf(row("user","New"))) }.isFailure)
    check(memory==before)
    root.deleteRecursively()
    println("Chat branch checks passed: atomic prefix, original preserved, no run reuse, ownership/version/quota, legacy dates, restart/family actions")
}
