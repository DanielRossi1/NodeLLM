package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import nodellm.core.Identity
import nodellm.core.Role
import java.io.File

fun main() {
    val root=File("build/history-body/workspace-tests").apply { deleteRecursively();mkdirs() }
    val storage=UserWorkspace(root);val search=ChatSearch(storage);val user="reader"
    fun row(text:String)=JsonObject().apply { addProperty("type","user");addProperty("text",text) }
    fun paged(title:String,texts:List<String>):JsonObject {
        var meta=storage.createPaged(user,title)
        texts.chunked(16).forEach { meta=storage.appendRows(user,meta.get("id").asString,meta.get("version").asLong,it.map(::row)) }
        return meta
    }
    val legacy=storage.saveChat(user,null,JsonObject().apply {
        addProperty("title","Legacy title");add("messages",JsonArray().apply { add(row("Caffè 🚀 literal a.*b <img>")) })
    })
    val large=paged("Large",List(80) { if(it==79)"Unique late body" else "Earlier $it" })
    val id=large.get("id").asString
    val first=search.search(user,"unique late",false,null)
    check((first["matches"] as List<*>).isEmpty());val cursor=first["next"] as JsonObject
    check(cursor.get("row").asInt==64) { "A request must not scan the whole long archive" }
    val second=search.search(user,"unique late",false,cursor)
    check((second["matches"] as List<*>).contains(id))
    fun matches(query:String,archived:Boolean=false):Set<String> {
        var next:JsonObject?=null;val ids=mutableSetOf<String>()
        do { val page=search.search(user,query,archived,next);ids+=(page["matches"] as List<*>).map { it as String };next=page["next"] as? JsonObject }while(next!=null)
        return ids
    }
    check(matches("CAFFE")==setOf(legacy.get("id").asString))
    check(matches("a.*b")==setOf(legacy.get("id").asString) && matches("a.+b").isEmpty())
    check(matches("🚀").isNotEmpty() && matches("<img>").isNotEmpty())
    storage.archive(user,id,true);check(matches("unique late").isEmpty() && matches("unique late",true)==setOf(id))
    val hidden=paged("Versioned",listOf("Hidden version only"));val hiddenId=hidden.get("id").asString
    storage.fork(user,hiddenId,hidden.get("version").asLong,0,"edit","Visible version only")
    check(matches("Hidden version only").isEmpty() && matches("Visible version only").size==1)
    check(matches("Versioned").size==1) { "Only the displayed current family version is searched" }
    storage.createPaged("other","Unique late foreign")
    check(search.search("other","CAFFE",false,null)["matches"]==emptyList<String>())
    storage.updateProfile(user,JsonObject().apply { addProperty("historyEnabled",false);addProperty("instructions","Private instructions secret") })
    check(matches("private instructions").isEmpty() && matches("CAFFE").isNotEmpty())
    fun hashes()=root.walkTopDown().filter { it.isFile }.associate { it.relativeTo(root).path to it.readBytes().contentHashCode() }
    val before=hashes();matches("CAFFE");matches("Nothing");check(hashes()==before)
    check(runCatching { search.search(user,"unique late",false,cursor) }.exceptionOrNull() is ChatSearchChanged)
    val routes=WorkspaceRoutes(storage);val owner=Identity(user,"key",Role.USER,setOf("inference:submit","jobs:read","jobs:cancel"))
    fun request(body:String,actor:Identity=owner,method:String="POST",type:String?="application/json")=
        routes.handle(actor,method,"/api/chats/search",type,body.toByteArray())!!
    check(request("""{"query":"caffe","archived":false}""").status==200)
    check(request("""{"query":"caffe","archived":false}""",owner.copy(userId="other")).body.contains("\"matches\":[]"))
    for(body in listOf("""{"query":"a","archived":false}""","""{"query":"caffe","archived":"false"}""",
        """{"query":"caffe","archived":false,"userId":"other"}""","""{"query":"caffe","archived":false,"cursor":null}""",
        """{"query":"caffe","archived":false,"cursor":{"snapshot":"bad","index":0,"row":0}}"""))check(request(body).status==400)
    check(request("{}",method="GET").status==405 && request("{}",type="text/plain").status==415)
    storage.updateProfile(user,JsonObject().apply { addProperty("historyEnabled",true) })
    val fresh=paged("For cursor",List(80) { "Body $it" })
    val ongoing=search.search(user,"never-found",false,null)["next"] as JsonObject
    fun resumed(c:JsonObject)=request("""{"query":"never-found","archived":false,"cursor":$c}""")
    check(resumed(ongoing.deepCopy().apply { addProperty("row",.5) }).status==400)
    check(resumed(ongoing.deepCopy().apply { addProperty("index",101) }).status==400)
    check(request("""{"query":"never-found","archived":false,"cursor":$ongoing}""",owner.copy(userId="other")).status==409)
    storage.renameFamily(user,fresh.get("id").asString,0,"Renamed while searching")
    check(resumed(ongoing).status==409)
    root.deleteRecursively()
    println("Chat body search checks passed: bounded pages, literal Unicode, owner/history-off/current family/archive scope, no writes, strict input and stale cursors")
}
