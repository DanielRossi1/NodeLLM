package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import nodellm.core.Identity
import nodellm.core.Role
import java.io.File
import java.util.UUID

fun main() {
    val root=File("build/message-hold/archive-tests").apply { deleteRecursively();mkdirs() }
    val attachments=AttachmentStore(root.resolve("files"));val workspace=UserWorkspace(root.resolve("chats"),attachments)
    fun row(type: String,text: String)=JsonObject().apply { addProperty("type",type);addProperty("text",text) }
    val file=attachments.create("u","note.txt",3,null);attachments.append("u",file.id,0,"abc".toByteArray())
    Attachments(attachments,executor={it.run()}).complete("u",file.id)
    val first=row("user","Question to remove").apply { add("attachments",JsonArray().apply {
        add(JsonObject().apply { addProperty("id",file.id);addProperty("name","note.txt");addProperty("bytes",3) }) }) }
    val tool=row("tool","Historical tool result").apply { addProperty("toolRunId",UUID.randomUUID().toString()) }
    val messages=listOf(first,tool,row("assistant","Answer to remove"),row("user","Kept question"),row("assistant","Kept answer"))
    var header=workspace.createPaged("u","Removal");val id=header.get("id").asString
    header=workspace.appendRows("u",id,header.get("version").asLong,messages)
    val originalVersion=header.get("version").asLong
    val branch=workspace.fork("u",id,originalVersion,3,"edit","Other version").get("id").asString
    check(runCatching { workspace.removeExchange("v",id,originalVersion,0) }.isFailure)
    check(runCatching { workspace.removeExchange("u",id,originalVersion-1,0) }.exceptionOrNull() is ChatVersionConflict)
    check(runCatching { workspace.removeExchange("u",id,originalVersion,1) }.isFailure) // Inert tool cards are not independent exchanges.
    val removed=workspace.removeExchange("u",id,originalVersion,2) // Selecting an answer removes its question too.
    check(removed.get("version").asLong==originalVersion+1 && removed.get("contextEdited").asBoolean)
    check(workspace.rows("u",id,0).getAsJsonArray("messages").map { it.asJsonObject.get("text").asString }==listOf("Kept question","Kept answer"))
    check(attachments.get("u",file.id)!=null) // The other version still references the attachment.
    check(workspace.rows("u",branch,0).getAsJsonArray("messages").size()==4)
    val restored=UserWorkspace(root.resolve("chats"),attachments)
    check(restored.chat("u",id)!!.get("contextEdited").asBoolean)
    restored.delete("u",branch);check(attachments.get("u",file.id)==null)
    val owner=Identity("u","test",Role.USER,setOf("inference:submit","jobs:read","jobs:cancel"));val routes=WorkspaceRoutes(restored)
    fun request(user: Identity,path: String,body: String)=routes.handle(user,"POST",path,"application/json",body.toByteArray())!!
    val version=removed.get("version").asLong
    check(request(owner.copy(userId="v"),"/api/chats/$id/remove","""{"expectedVersion":$version,"index":0}""").status==404)
    check(request(owner,"/api/chats/$id/remove","""{"expectedVersion":${version-1},"index":0}""").status==409)
    check(request(owner,"/api/chats/$id/remove","""{"expectedVersion":$version,"index":0.1}""").status==400)
    check(request(owner,"/api/chats/$id/remove","""{"expectedVersion":$version,"index":-1}""").status==400)
    restored.updateProfile("u",JsonInput.objectFrom("""{"historyEnabled":false}""".toByteArray()))
    check(request(owner,"/api/chats/$id/remove","""{"expectedVersion":$version,"index":0}""").status==200)
    check(restored.rows("u",id,0).getAsJsonArray("messages").size()==0)
    val next=restored.chat("u",id)!!.get("version").asLong
    restored.updateProfile("u",JsonInput.objectFrom("""{"historyEnabled":true}""".toByteArray()))
    restored.appendRows("u",id,next,listOf(row("user","New question")))
    check(restored.chat("u",id)!!.get("contextEdited").asBoolean)
    val legacy=restored.saveChat("u",null,JsonObject().apply { addProperty("title","Legacy");add("messages",JsonArray().apply { add(row("user","Old")) }) }).get("id").asString
    restored.updateProfile("u",JsonInput.objectFrom("""{"historyEnabled":false}""".toByteArray()))
    val migrated=restored.migrate("u",legacy)
    restored.removeExchange("u",legacy,migrated.get("version").asLong,0)
    check(restored.rows("u",legacy,0).getAsJsonArray("messages").size()==0)
    restored.updateProfile("u",JsonInput.objectFrom("""{"historyEnabled":true}""".toByteArray()))
    val detached=request(owner,"/api/chats/archive","""{"title":"Local deletion saved later","contextEdited":true}""")
    check(detached.status==201 && detached.body.contains("\"contextEdited\":true"))
    check(request(owner,"/api/chats/archive","""{"title":"Bad","contextEdited":"true"}""").status==400)
    val detachedId=JsonInput.objectFrom(detached.body.toByteArray()).get("id").asString
    check(request(owner,"/api/chats/$detachedId/detach","""{"expectedVersion":0}""").status==409)
    check(request(owner.copy(userId="v"),"/api/chats/$detachedId/detach","""{"expectedVersion":1}""").status==404)
    val fresh=restored.createPaged("u","Metadata only");val freshId=fresh.get("id").asString
    val marked=request(owner,"/api/chats/$freshId/detach","""{"expectedVersion":${fresh["version"]}}""")
    check(marked.status==200 && restored.chat("u",freshId)!!.get("contextEdited").asBoolean)
    check(restored.chat("u",freshId)!!.get("version").asLong==fresh.get("version").asLong+1)
    val memory=mutableMapOf<String,JsonObject>();var fail=false
    val archive=PagedChatArchive({ _,name->memory[name]?.deepCopy() },{ _,name,value->
        if(fail && name.endsWith(".meta"))error("disk full");memory[name]=value.deepCopy()
    },{ _,name->memory.remove(name);Unit },{ System.currentTimeMillis() })
    val atomic=archive.create("u","Atomic",initial=messages.map { it.deepCopy().apply { remove("attachments") } });val atomicId=atomic.get("id").asString
    fail=true;check(runCatching { archive.removeExchange("u",atomicId,atomic.get("version").asLong,0) }.isFailure)
    check(archive.rows("u",atomicId,0).getAsJsonArray("messages").size()==5 && memory.keys.count { ".record." in it }==5)
    fail=false;archive.removeExchange("u",atomicId,atomic.get("version").asLong,0)
    check(memory.keys.count { ".record." in it }==2)
    root.deleteRecursively()
    println("Chat removal checks passed: whole exchange/tool coherence, exact retained rows, ownership/409, restart/context detachment, empty/disabled history, shared attachments and atomic rollback")
}
