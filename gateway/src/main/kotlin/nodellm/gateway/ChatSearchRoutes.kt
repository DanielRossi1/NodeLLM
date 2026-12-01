package nodellm.gateway

internal class ChatSearchRoutes(private val storage: UserWorkspace) {
    fun handle(user: String,method: String,path: String,body: ByteArray): Reply? {
        if(path!="/api/chats/search")return null
        if(method!="POST")return Reply.error(405,"METHOD_NOT_ALLOWED","Method not supported")
        val fields=JsonFields(body,setOf("query","archived"),setOf("cursor"))
        val archived=fields.data.get("archived").also { require(it.isJsonPrimitive && it.asJsonPrimitive.isBoolean) }.asBoolean
        val cursor=if(fields.has("cursor"))fields.data.get("cursor").also { require(it.isJsonObject) }.asJsonObject else null
        return try { Reply.json(200,ChatSearch(storage).search(user,fields.string("query",120),archived,cursor)) }
        catch(_: ChatSearchChanged) { Reply.error(409,"SEARCH_CHANGED","Chat history changed. Search again.") }
    }
}
