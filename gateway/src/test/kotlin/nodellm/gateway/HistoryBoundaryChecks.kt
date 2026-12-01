package nodellm.gateway

import com.google.gson.JsonObject
import nodellm.core.*
import java.security.MessageDigest

fun main() {
    val workspace=UserWorkspace();val routes=WorkspaceRoutes(workspace);val identity=Identity("boundary-owner","fixture",Role.USER,Scopes.user)
    fun call(path: String,data: JsonObject,method: String="POST")=routes.handle(identity,method,path,"application/json",data.toString().toByteArray())!!
    fun upload(text: String,hash: String?=null): String {
        val sha=hash?:MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it.toInt()and 255) }
        val begin=call("/api/history/import",JsonObject().apply { addProperty("bytes",text.toByteArray().size);addProperty("sha256",sha) });check(begin.status==201)
        val id=JsonInput.objectFrom(begin.body.toByteArray()).get("id").asString
        val chunk=call("/api/history/transfers/$id/chunks",JsonObject().apply { addProperty("offset",0);addProperty("text",text) });check(chunk.status==200)
        return id
    }
    for(text in listOf("{not json}","{\"version\":1.5}","{\"nested\":${"[".repeat(30)}0${"]".repeat(30)}}","{\"text\":\"\\ud800\"}","{\"a\":1,\"a\":2}")) {
        val id=upload(text);check(call("/api/history/transfers/$id/commit",JsonObject()).status==400)
        check(workspace.list(identity.userId).isEmpty());call("/api/history/transfers/$id",JsonObject(),"DELETE")
    }
    val id=upload("{}","0".repeat(64));check(call("/api/history/transfers/$id/commit",JsonObject()).status==400)
    call("/api/history/transfers/$id",JsonObject(),"DELETE")
    val started=call("/api/history/import",JsonObject().apply { addProperty("bytes",2);addProperty("sha256","0".repeat(64)) })
    val next=JsonInput.objectFrom(started.body.toByteArray()).get("id").asString
    check(call("/api/history/transfers/$next/chunks",JsonObject().apply { addProperty("offset",1);addProperty("text","a") }).status==409)
    check(call("/api/history/transfers/$next/chunks",JsonObject().apply { addProperty("offset",0);addProperty("text","abc") }).status==413)
    check(call("/api/history/export",JsonObject()).status==409)
    call("/api/history/transfers/$next",JsonObject(),"DELETE")
    check(call("/api/history/import",JsonObject().apply { addProperty("bytes",HistoryFormat.MAX_BYTES+1);addProperty("sha256","0".repeat(64)) }).status==413)
    val transfer=HistoryTransfers({ _,_,_->"{}" },{ _,_->JsonObject() })
    transfer.begin("a","export");transfer.begin("b","export");check(runCatching { transfer.begin("c","export") }.exceptionOrNull() is HistoryBusy)
    check(workspace.profile(identity.userId).get("historyEnabled").asBoolean)
    val empty=HistoryJson.parse("""{"format":"nodellm-history","version":1,"exportedAt":1,"attachments":"notes-only","chats":[],"projects":[]}""")
    repeat(3) { index -> empty.getAsJsonArray("chats").add(JsonObject().apply {
        addProperty("id",java.util.UUID.randomUUID().toString());add("messages",com.google.gson.JsonArray().apply { repeat(1400) { add(JsonObject()) } })
    }) }
    check(runCatching { HistoryFormat.validate(empty) }.exceptionOrNull() is HistoryLimit)
    println("History boundary checks passed: invalid syntax/types/depth/duplicate keys/surrogates and SHA -> 400 without writes; offsets/one-owner -> 409, byte/global caps, unchanged profile")
}
