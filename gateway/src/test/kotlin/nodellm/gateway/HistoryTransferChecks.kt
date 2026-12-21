package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import nodellm.core.*
import java.io.File
import java.security.MessageDigest
import java.util.UUID

fun main() {
    val root=File("build/history-transfer/tests").apply { deleteRecursively();mkdirs() }
    val store=UserWorkspace(root);val user="transfer-owner";val other="transfer-other"
    val identity=Identity(user,"fixture",Role.USER,Scopes.user);val routes=WorkspaceRoutes(store)
    fun request(method: String,path: String,data: String="{}",asUser: Identity=identity): JsonObject {
        val reply=routes.handle(asUser,method,path,"application/json",data.toByteArray())!!
        check(reply.status<300) { "${reply.status}: ${reply.body}" };return JsonInput.objectFrom(reply.body.toByteArray(),HistoryFormat.MAX_BYTES)
    }
    fun row(type: String,text: String)=JsonObject().apply { addProperty("type",type);addProperty("text",text);addProperty("createdAt",1234) }
    val project=request("POST","/api/projects","""{"title":"Original work"}""");val projectId=project.get("id").asString
    request("POST","/api/projects/$projectId/files/write","""{"path":"src/main.js","content":"return 55;","expectedVersion":0}""")
    val normal=store.saveChat(user,null,JsonObject().apply { addProperty("title","Normal\n🚀");add("messages",JsonArray().apply { add(row("user","Untouched")) }) })
    var chat=store.createPaged(user,"Work 🚀",projectId=projectId);val id=chat.get("id").asString
    chat=store.appendRows(user,id,chat.get("version").asLong,listOf(row("user","Compute 🚀"),row("assistant","55").apply { addProperty("complete",false);addProperty("jobId",UUID.randomUUID().toString());addProperty("jobState","RUNNING") }))
    val branch=store.fork(user,id,chat.get("version").asLong,0,"edit","New question")
    store.archiveFamily(user,id,true);store.renameFamily(user,id,0,"Renamed work")
    val exported=request("POST","/api/history/export");val transfer=exported.get("id").asString
    val buffer=StringBuilder();var offset=0
    do { val chunk=request("GET","/api/history/transfers/$transfer/chunks/$offset");buffer.append(chunk.get("text").asString);offset=chunk.get("next").asInt }while(!chunk.get("done").asBoolean)
    val portable=HistoryJson.parse(buffer.toString());HistoryFormat.validate(portable)
    check(portable.getAsJsonArray("chats").size()==3&&portable.getAsJsonArray("projects").size()==1)
    check(!buffer.contains("jobId")&&!buffer.contains("RUNNING"));check(store.chat(user,id)!!.get("archived").asBoolean)
    val denied=routes.handle(identity.copy(userId=other),"GET","/api/history/transfers/$transfer/chunks/0",null,byteArrayOf())!!;check(denied.status==404)
    request("DELETE","/api/history/transfers/$transfer")
    val single=request("POST","/api/history/export",JsonObject().apply { addProperty("chatId",branch.get("id").asString);addProperty("versionOnly",true) }.toString())
    val singleData=HistoryJson.parse(store.historyBackup(user,single.get("id").asString))
    check(singleData.getAsJsonArray("chats").size()==1&&!singleData.getAsJsonArray("chats")[0].asJsonObject.has("parentId"))
    request("DELETE","/api/history/transfers/${single.get("id").asString}")
    fun upload(text: String): String {
        val hash=MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it.toInt()and 255) }
        val started=request("POST","/api/history/import","""{"bytes":${text.toByteArray().size},"sha256":"$hash"}""")
        val key=started.get("id").asString;var cursor=0
        while(cursor<text.length) { var end=minOf(text.length,cursor+5000);if(end<text.length&&text[end-1].isHighSurrogate())end--
            request("POST","/api/history/transfers/$key/chunks",JsonObject().apply { addProperty("offset",cursor);addProperty("text",text.substring(cursor,end)) }.toString());cursor=end }
        return key
    }
    val importId=upload(buffer.toString());val result=request("POST","/api/history/transfers/$importId/commit")
    check(request("POST","/api/history/transfers/$importId/commit")==result) // Lost-reply retry within the same transfer is idempotent.
    check(result.get("importedChats").asInt==3&&result.get("importedProjects").asInt==1)
    request("DELETE","/api/history/transfers/$importId")
    val restored=UserWorkspace(root);val copies=result.getAsJsonArray("chatIds").map { restored.chat(user,it.asString)!! }
    val work=copies.filter { it.has("projectId") };check(work.size==2&&work.map { it.get("projectId").asString }.distinct().size==1)
    check(copies.single { !it.has("projectId") }.get("title").asString=="Normal 🚀") // saved on one line (newlines become a space); the emoji survives the round trip
    check(work.all { it.get("archived").asBoolean&&it.get("title").asString=="Renamed work" })
    val child=work.first { it.has("parentId") };check(child.get("parentId").asString in work.map { it.get("id").asString })
    check(child.get("id")!=branch.get("id")&&child.get("projectId").asString!=projectId)
    check(restored.readForModel(user,child.get("projectId").asString,"src/main.js").get("content").asString=="return 55;")
    check(restored.chat(other,child.get("id").asString)==null&&restored.chat(user,normal.get("id").asString)==normal)
    store.updateProfile(user,JsonObject().apply { addProperty("historyEnabled",false) })
    check(routes.handle(identity,"POST","/api/history/import","application/json","{}".toByteArray())!!.status==409)
    check(!store.profile(user).get("historyEnabled").asBoolean)
    val bad=portable.deepCopy().apply { addProperty("permissions","master") };check(runCatching { HistoryFormat.validate(bad) }.isFailure)
    check(runCatching { HistoryJson.parse("{\"a\":1,\"a\":2}") }.isFailure)
    check(runCatching { HistoryJson.parse("{a:1}") }.isFailure)
    check(runCatching { HistoryJson.parse("{\"a\":null}") }.isFailure)
    val notes=HistoryFormat.inert(row("user","File").apply { add("attachments",JsonArray().apply { add(JsonObject().apply { addProperty("id",UUID.randomUUID().toString());addProperty("name","private.pdf");addProperty("bytes",42) }) }) })
    check(!notes.has("attachments")&&notes.getAsJsonArray("attachmentNotes")[0].asJsonObject.get("name").asString=="private.pdf")
    val traversal=portable.deepCopy();traversal.getAsJsonArray("projects")[0].asJsonObject.getAsJsonArray("files")[0].asJsonObject.addProperty("path","../bad")
    check(runCatching { HistoryFormat.validate(traversal) }.isFailure)
    var clock=1000L;val transfers=HistoryTransfers({ _,_,_->"{}" },{ _,_->JsonObject() },{ clock })
    val expired=transfers.begin(user,"export").get("id").asString;clock+=600001;check(runCatching { transfers.chunk(user,expired,0) }.exceptionOrNull() is NoSuchElementException)
    val held1=transfers.begin(user,"export").get("id").asString;val held2=transfers.begin("other-user","export").get("id").asString
    clock+=540000;transfers.chunk(user,held1,0)
    clock+=540000;check(runCatching { transfers.chunk(user,held1,0) }.exceptionOrNull() is NoSuchElementException) { "absolute expiry despite touches" }
    check(transfers.begin("third-user","export").has("id")) { "slot freed after absolute expiry" }
    println("History transfers passed: owner/chunks/SHA, legacy+paged+branches+Work roundtrip/restart, inert IDs/notes, exact-source preservation, history-off, strict format/path rejection, expiry, idempotent commit")
}
