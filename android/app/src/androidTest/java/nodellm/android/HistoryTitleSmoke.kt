package nodellm.android

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.UUID

/** Headless native endpoint test; no profile, model or generation changes. */
object HistoryTitleSmoke {
    fun check(node: NodeRuntime): Map<String,Any> {
        val profile=node.gateway.nativeDispatch(node.master,"GET","/api/profile",null).body
        check(JsonParser.parseString(profile).asJsonObject["historyEnabled"].asBoolean) { "History disabled: postpone native fixture" }
        fun call(method: String,path: String,body: String=""): JsonObject {
            val reply=node.gateway.nativeDispatch(node.master,method,path,if(body.isEmpty())null else "application/json",body.toByteArray())
            check(reply.status in 200..299) { "Fixture request failed: $method $path ${reply.status}" }
            return JsonParser.parseString(reply.body).asJsonObject
        }
        var id: String?=null
        try {
            val created=call("POST","/api/chats/archive","""{"title":"Fixture titolo ${UUID.randomUUID()}"}""");id=created["id"].asString
            val original=call("POST","/api/chats/$id/messages","""{"expectedVersion":${created["version"]},"messages":[{"type":"user","text":"Fixture question"}]}""")
            val child=call("POST","/api/chats/$id/fork","""{"expectedVersion":${original["version"]},"index":0,"mode":"edit","text":"Fixture branch"}""")["id"].asString
            val body=JsonObject().apply { addProperty("title","Caffè <tag> 🚀");addProperty("expectedTitleVersion",0) }.toString()
            val renamed=call("POST","/api/chats/$child/title",body)
            check(renamed["title"].asString=="Caffè <tag> 🚀" && renamed["titleVersion"].asLong==1L)
            val branches=call("GET","/api/chats/$id/branches")["branches"].asJsonArray
            check(branches.size()==2 && branches.all { it.asJsonObject["title"].asString=="Caffè <tag> 🚀" })
            check(call("GET","/api/chats/$id")["version"]==original["version"])
            check(node.gateway.nativeDispatch(node.master,"POST","/api/chats/$id/title","application/json",body.toByteArray()).status==409)
            call("POST","/api/chats/$id/messages","""{"expectedVersion":${original["version"]},"messages":[{"type":"user","text":"Continue after rename"}]}""")
            check(call("GET","/api/chats/$id")["title"].asString=="Caffè <tag> 🚀")
            return mapOf("sharedFamilyTitle" to true,"titleConflict409" to true,"messageVersionUnchanged" to true,"appendContinues" to true,"literalUnicode" to true,"profileNotModified" to true,"modelNotModified" to true)
        }finally{
            if(id!=null)call("DELETE","/api/chats/$id/family")
            check(node.gateway.nativeDispatch(node.master,"GET","/api/profile",null).body==profile)
        }
    }
}
