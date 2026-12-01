package nodellm.gateway

import java.util.UUID

internal class ChatBranchRoutes(private val storage: UserWorkspace, private val runs: RunOwnerCleanup = RunOwnerCleanup.NONE) {
    fun handle(user: String,method: String,path: String,body: ByteArray): Reply? {
        if(!path.startsWith("/api/chats/")) return null
        val parts=path.removePrefix("/api/chats/").split('/')
        if(parts.size!=2 || parts[1] !in setOf("fork","branches","family","title")) return null
        val id=parts[0];UUID.fromString(id)
        if(storage.chat(user,id)==null) return Reply.error(404,"NOT_FOUND","Chat unavailable")
        return when {
            parts[1]=="branches" && method=="GET" -> Reply.json(200,mapOf("branches" to storage.family(user,id)))
            parts[1]=="title" && method=="POST" -> {
                val fields=JsonFields(body,setOf("title","expectedTitleVersion"))
                Reply.json(200,storage.renameFamily(user,id,fields.long("expectedTitleVersion"),fields.string("title",120)))
            }
            parts[1]=="fork" && method=="POST" -> {
                val fields=JsonFields(body,setOf("expectedVersion","index","mode"),setOf("text"))
                val text=if(fields.has("text")) fields.string("text",32000) else null
                Reply.json(201,storage.fork(user,id,fields.long("expectedVersion"),fields.int("index"),fields.string("mode",16),text))
            }
            parts[1]=="family" && method=="DELETE" -> {
                storage.family(user,id).forEach { runs.removeChat(storage,user,it.get("id").asString) }
                Reply.json(200,mapOf("deleted" to true))
            }
            parts[1]=="family" && method=="PATCH" -> {
                val fields=JsonFields(body,setOf("archived"));val flag=fields.data.get("archived")
                require(flag.isJsonPrimitive && flag.asJsonPrimitive.isBoolean)
                Reply.json(200,mapOf("branches" to storage.archiveFamily(user,id,flag.asBoolean)))
            }
            else -> Reply.error(405,"METHOD_NOT_ALLOWED","Method not supported")
        }
    }
}
