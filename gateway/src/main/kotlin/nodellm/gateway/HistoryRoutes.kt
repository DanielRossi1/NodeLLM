package nodellm.gateway

internal class HistoryRoutes(private val transfers: HistoryTransfers,private val workspace: UserWorkspace) {
    fun handle(user: String,method: String,path: String,body: ByteArray,master: Boolean=false): Reply {
        if(path=="/api/history/export"&&method=="POST") {
            val fields=JsonFields(body,emptySet(),setOf("chatId","versionOnly"))
            val single=fields.has("versionOnly")&&HistoryFormat.flag(fields.data,"versionOnly");require(!single||fields.has("chatId"))
            return Reply.json(201,transfers.begin(user,"export",family=if(fields.has("chatId"))fields.string("chatId",36) else null,versionOnly=single,master=master))
        }
        if(path=="/api/history/import"&&method=="POST") {
            if(!workspace.profile(user).get("historyEnabled").asBoolean)throw HistoryDisabled()
            val fields=JsonFields(body,setOf("bytes","sha256"));return Reply.json(201,transfers.begin(user,"import",fields.int("bytes"),fields.string("sha256",64),master=master))
        }
        val parts=path.removePrefix("/api/history/transfers/").split('/')
        if(!path.startsWith("/api/history/transfers/")||parts.size !in 1..3)return Reply.error(404,"NOT_FOUND","History operation unavailable.")
        val id=parts[0]
        return when {
            method=="GET"&&parts.size==3&&parts[1]=="chunks" -> Reply.json(200,transfers.chunk(user,id,parts[2].toInt()))
            method=="POST"&&parts.size==2&&parts[1]=="chunks" -> {
                val fields=JsonFields(body,setOf("offset","text"));Reply.json(200,transfers.append(user,id,fields.int("offset"),fields.string("text",6000)))
            }
            method=="POST"&&parts.size==2&&parts[1]=="commit" -> { JsonFields(body,emptySet());Reply.json(201,transfers.commit(user,id)) }
            method=="DELETE"&&parts.size==1 -> { transfers.delete(user,id);Reply.json(200,mapOf("deleted" to true)) }
            else -> Reply.error(405,"METHOD_NOT_ALLOWED","Method not supported.")
        }
    }
}
