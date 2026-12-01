package nodellm.gateway

import com.google.gson.JsonObject
import java.io.File

fun main() {
    val root=File.createTempFile("projects-","",File(System.getProperty("java.io.tmpdir"))).apply { delete();mkdirs() }
    try {
        val workspace=UserWorkspace(root)
        fun call(user: String,method: String,path: String,body: String="{}")=workspace.projectRoute(user,method,path,body.toByteArray())!!
        fun create(user: String,title: String)=com.google.gson.JsonParser.parseString(call(user,"POST","/api/projects","""{"title":"$title"}""").text()).asJsonObject
        val a=create("alice","<script>literal</script>");val id=a.get("id").asString
        check(call("alice","GET","/api/projects").text().contains("literal"))
        check(runCatching { call("bob","GET","/api/projects/$id") }.exceptionOrNull() is NoSuchElementException)
        val file=JsonObject().apply { addProperty("path","src/main.js");addProperty("content","print(6*7)");addProperty("expectedVersion",0) }
        call("alice","POST","/api/projects/$id/files/write",file.toString())
        file.addProperty("content","print(43)")
        check(runCatching { call("alice","POST","/api/projects/$id/files/write",file.toString()) }.exceptionOrNull() is ProjectChanged)
        val read=call("alice","POST","/api/projects/$id/files/read","""{"path":"src/main.js"}""").text();check(read.contains("6*7"))
        for(path in listOf("../escape.js","/absolute","a/../b","a\\b","a/","a//b","C:secret")) {
            file.addProperty("path",path);check(runCatching { call("alice","POST","/api/projects/$id/files/write",file.toString()) }.exceptionOrNull() is IllegalArgumentException)
        }
        file.addProperty("path","src");check(runCatching { call("alice","POST","/api/projects/$id/files/write",file.toString()) }.isFailure)
        file.addProperty("path","big.txt");file.addProperty("content","x".repeat(ProjectLimits.MAX_FILE_BYTES+1));check(runCatching { call("alice","POST","/api/projects/$id/files/write",file.toString()) }.isFailure)
        val chat=workspace.saveChat("alice",null,JsonObject().apply { addProperty("title","Work chat");addProperty("projectId",id);add("messages",com.google.gson.JsonArray().apply { add(JsonObject().apply { addProperty("type","user");addProperty("text","original") }) }) })
        val chatId=chat.get("id").asString;workspace.migrate("alice",chatId);check(workspace.chat("alice",chatId)!!.get("projectId").asString==id)
        val fork=workspace.fork("alice",chatId,workspace.chat("alice",chatId)!!.get("version").asLong,0,"edit","changed");check(fork.get("projectId").asString==id)
        check(UserWorkspace(root).projectRoute("alice","GET","/api/projects/$id",byteArrayOf())!!.text().contains("src/main.js"))
        call("alice","DELETE","/api/projects/$id");check(workspace.chat("alice",chatId)!!.get("projectId")==null)
        check(call("alice","GET","/api/projects").text().contains("[]"));check(workspace.chat("alice",chatId)!=null)
        val b=create("alice","Quota").get("id").asString
        repeat(32){index->file.addProperty("path","$index.js");file.addProperty("content","x".repeat(ProjectLimits.MAX_FILE_BYTES));call("alice","POST","/api/projects/$b/files/write",file.toString())}
        file.addProperty("path","overflow.js");file.addProperty("content","x");check(runCatching {call("alice","POST","/api/projects/$b/files/write",file.toString())}.isFailure)
        check(RequestBodyLimits.maximumBytes("POST","/api/projects/$b/files/write",null)==ProjectLimits.MAX_FILE_RECORD_BYTES && RequestBodyLimits.maximumBytes("POST","/api/projects",null)==65_536) { "file write body limit" }
        println("Project checks passed: owner isolation, persistence, conflicts, safe virtual paths, quotas, membership/migration and deletion preserving chats")
    }finally { root.deleteRecursively() }
}
private fun Reply.text()=body
