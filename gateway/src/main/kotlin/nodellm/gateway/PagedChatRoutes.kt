package nodellm.gateway

import com.google.gson.JsonObject
import java.util.UUID

internal class PagedChatRoutes(private val storage: UserWorkspace) {
    fun handle(user: String,method: String,path: String,body: ByteArray): Reply? {
        if (path == "/api/chats/archive") {
            if (method != "POST") return Reply.error(405,"METHOD_NOT_ALLOWED","Method not supported")
            val fields = JsonFields(body,setOf("title"),setOf("contextEdited","projectId"))
            val edited = fields.has("contextEdited") && fields.data.get("contextEdited").also {
                require(it.isJsonPrimitive && it.asJsonPrimitive.isBoolean)
            }.asBoolean
            return Reply.json(201,storage.createPaged(user,fields.string("title",120),edited,if(fields.has("projectId"))fields.string("projectId",36) else null))
        }
        if (!path.startsWith("/api/chats/")) return null
        val parts = path.removePrefix("/api/chats/").split('/')
        if (parts.size < 2 || parts[1] !in setOf("migrate","rows","messages","remove","detach")) return null
        val id = parts[0]; UUID.fromString(id)
        val chat = storage.chat(user,id) ?: return Reply.error(404,"NOT_FOUND","Chat unavailable")
        // A small chat is still one legacy record until its first incremental save: it answers /rows as one page, and /migrate converts it.
        if (chat.get("paged")?.asBoolean != true && parts[1] != "migrate") return legacy(chat,method,parts)
        return when {
            parts.size == 2 && parts[1] == "migrate" && method == "POST" -> {
                JsonFields(body,emptySet()); Reply.json(200,storage.migrate(user,id))
            }
            parts.size == 2 && parts[1] == "detach" && method == "POST" -> {
                val data = JsonInput.objectFrom(body); require(data.keySet() == setOf("expectedVersion"))
                Reply.json(200,storage.detachContext(user,id,integer(data,"expectedVersion")))
            }
            parts.size == 2 && parts[1] == "remove" && method == "POST" -> {
                val data = JsonInput.objectFrom(body); require(data.keySet() == setOf("expectedVersion","index"))
                val index = integer(data,"index").also { require(it in 0..2047) }.toInt()
                Reply.json(200,storage.removeExchange(user,id,integer(data,"expectedVersion"),index))
            }
            parts.size == 3 && parts[1] == "rows" && method == "GET" -> Reply.json(200,storage.rows(user,id,parts[2].toInt()))
            parts.size == 2 && parts[1] == "messages" && method == "POST" -> {
                val data = JsonInput.objectFrom(body); require(data.keySet() == setOf("expectedVersion","messages"))
                require(data.get("messages").isJsonArray)
                Reply.json(200,storage.appendRows(user,id,integer(data,"expectedVersion"),data.getAsJsonArray("messages").map { it.asJsonObject }))
            }
            parts.size == 3 && parts[1] == "messages" && method == "PATCH" -> {
                val data = JsonInput.objectFrom(body); require(data.keySet() == setOf("expectedVersion","offset","text","changes"))
                require(data.get("text").isJsonPrimitive && data.get("text").asJsonPrimitive.isString)
                require(data.get("changes").isJsonObject)
                val offset = integer(data,"offset").also { require(it in 0..128000) }.toInt()
                Reply.json(200,storage.patchRow(user,id,integer(data,"expectedVersion"),parts[2].toInt(),offset,data.get("text").asString,data.getAsJsonObject("changes")))
            }
            else -> Reply.error(405,"METHOD_NOT_ALLOWED","Method not supported")
        }
    }
    private fun legacy(chat: JsonObject,method: String,parts: List<String>): Reply {
        if (parts[1] != "rows" || parts.size != 3 || method != "GET") return Reply.error(409,"NOT_PAGED","This chat is not in the incremental format yet. Migrate it first.")
        require(parts[2].toInt() == 0)
        return Reply.json(200,JsonObject().apply { add("messages",chat.getAsJsonArray("messages")); addProperty("version",chat.get("version")?.asLong ?: 0L); addProperty("start",0) })
    }
    private fun integer(data: JsonObject,key: String): Long {
        val value = data.get(key); require(value.isJsonPrimitive && value.asJsonPrimitive.isNumber)
        return runCatching { value.asBigDecimal.longValueExact() }.getOrElse { throw IllegalArgumentException("Invalid integer") }
    }
}
