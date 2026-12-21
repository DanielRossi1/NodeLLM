package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import nodellm.core.Identity
import nodellm.core.Role
import java.io.File
import java.util.UUID

fun main() {
    val root=File("build/history-rename/workspace-tests").apply { deleteRecursively();mkdirs() }
    val workspace=UserWorkspace(root);val user="u"
    fun row(text: String)=JsonObject().apply { addProperty("type","user");addProperty("text",text) }
    val legacy=JsonObject().apply { addProperty("title","Old");add("messages",JsonArray().apply { add(row("Original")) }) }
    val old=workspace.saveChat(user,null,legacy);val id=old.get("id").asString
    // Regression: an auto-title with newlines or control characters is stored on one line (create, both protocols), never rejected.
    val messy=workspace.saveChat(user,null,JsonObject().apply { addProperty("title","Fix this\n\n  code:\tnow\u0000 please");add("messages",JsonArray().apply { add(row("Original")) }) })
    check(messy.get("title").asString=="Fix this code: now please") { messy.get("title").asString }
    check(workspace.chat(user,messy.get("id").asString)!!.get("title").asString=="Fix this code: now please")
    check(workspace.createPaged(user,"Line one\r\nline two\u2028end").get("title").asString=="Line one line two end")
    check(ChatTitles.sanitize("\n\t ")==ChatTitles.FALLBACK && ChatTitles.sanitize("x".repeat(119)+"😀").length==119)
    check(runCatching { workspace.renameFamily(user,messy.get("id").asString,0,ChatTitles.sanitize("a\nb")) }.isSuccess)
    val renamed=workspace.renameFamily(user,id,0,"  Caffè <img> 🚀  ")
    check(renamed.get("title").asString=="Caffè <img> 🚀" && renamed.get("titleVersion").asLong==1L)
    check(renamed.get("updatedAt")==old.get("updatedAt") && renamed.get("messages")==old.get("messages"))
    workspace.saveChat(user,id,legacy) // A stale autosave cannot undo the canonical title.
    check(workspace.chat(user,id)!!.get("title").asString=="Caffè <img> 🚀")
    val paged=workspace.migrate(user,id);val version=paged.get("version").asLong
    val child=workspace.fork(user,id,version,0,"edit","Changed");val childId=child.get("id").asString
    val second=workspace.renameFamily(user,childId,1,"Shared family title")
    check(second.get("titleVersion").asLong==2L)
    check(workspace.family(user,childId).size==2 && workspace.family(user,id).all { it.get("title").asString=="Shared family title" })
    check(workspace.chat(user,id)!!.get("version").asLong==version)
    workspace.appendRows(user,id,version,listOf(row("Continued"))) // Rename does not invalidate message append checkpoints.
    check(runCatching { workspace.renameFamily(user,id,1,"Lost update") }.exceptionOrNull() is ChatVersionConflict)
    check(runCatching { workspace.renameFamily("v",id,2,"Other owner") }.isFailure)
    for(title in listOf(" ","x".repeat(121),"line\nline","nul\u0000"))check(runCatching { workspace.renameFamily(user,id,2,title) }.isFailure)
    val restored=UserWorkspace(root);check(restored.chat(user,id)!!.get("title").asString=="Shared family title")
    restored.updateProfile(user,JsonInput.objectFrom("""{"historyEnabled":false}""".toByteArray()))
    restored.renameFamily(user,childId,2,"Archived metadata")
    val owner=Identity(user,"fixture",Role.USER,setOf("inference:submit","jobs:read","jobs:cancel"));val routes=WorkspaceRoutes(restored)
    fun rename(actor: Identity,body: String)=routes.handle(actor,"POST","/api/chats/$childId/title","application/json",body.toByteArray())!!
    check(rename(owner.copy(userId="v"),"""{"title":"Wrong","expectedTitleVersion":3}""").status==404)
    check(rename(owner,"""{"title":"Conflict","expectedTitleVersion":1}""").status==409)
    check(rename(owner,"""{"title":"Fraction","expectedTitleVersion":3.2}""").status==400)
    check(rename(owner,"""{"title":"Extra","expectedTitleVersion":3,"permission":"master"}""").status==400)
    check(rename(owner,"""{"title":"API title","expectedTitleVersion":3}""").status==200)
    restored.delete(user,id);check(restored.chat(user,childId)!!.get("title").asString=="API title")
    val hash=java.security.MessageDigest.getInstance("SHA-256").digest(user.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
    check(root.resolve("$hash/$id.title.json").isFile)
    restored.deleteFamily(user,childId);check(!root.resolve("$hash/$id.title.json").exists())
    val storage=mutableMapOf<String,JsonObject>();var fail=false
    val titles=ChatTitles({ _,name->storage[name]?.deepCopy() },{ _,name,value->if(fail)error("Commit failed") else storage[name]=value.deepCopy() },{ _,name->storage.remove(name);Unit })
    val chat=JsonObject().apply { addProperty("id",UUID.randomUUID().toString());addProperty("title","Initial") }
    titles.rename(user,chat,0,"Committed");fail=true
    check(runCatching { titles.rename(user,chat,1,"Lost") }.isFailure)
    check(titles.decorate(user,chat).get("title").asString=="Committed")
    root.deleteRecursively()
    println("Chat title checks passed: shared atomic title, stale autosave/migration/fork/restart, independent message version/order, owner/409/validation, history-off, last-version cleanup and commit failure")
}
