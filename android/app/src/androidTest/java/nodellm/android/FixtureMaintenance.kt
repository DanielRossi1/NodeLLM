package nodellm.android

import com.google.gson.JsonParser

/** Test APK only: cleanup an identified timeline fixture and restore a discovered model/preset. */
object FixtureMaintenance {
    fun repair(node: NodeRuntime,modelName: String,fixture: String?): Map<String,Any> {
        check(node.engine.idle()) { "User work is active: postpone fixture recovery" }
        var removed=false
        if(fixture!=null) {
            val header=node.gateway.nativeDispatch(node.master,"GET","/api/chats/$fixture",null)
            if(header.status==200) {
                val meta=JsonParser.parseString(header.body).asJsonObject
                check(meta.get("title").asString=="Fixture cronologia virtualizzata" && meta.get("totalMessages").asInt==2048)
                val page=node.gateway.nativeDispatch(node.master,"GET","/api/chats/$fixture/rows/0",null)
                val first=JsonParser.parseString(page.body).asJsonObject.getAsJsonArray("messages")[0].asJsonObject
                check(first.get("text").asString=="Fixture messaggio 0 🚀"+"\nDettaglio documento.".repeat(90))
                check(node.gateway.nativeDispatch(node.master,"DELETE","/api/chats/$fixture/family",null).status==200);removed=true
            }else check(header.status==404)
        }
        val selected=node.modelStorage.registry.list().filter { it.displayName.contains(modelName,ignoreCase=true) }.single()
        val preset=node.modelStorage.preset(selected.id)
        node.modelStorage.load(selected.id)
        check(node.modelStorage.activeId()==selected.id && node.backend.models.isNotEmpty())
        check(node.modelStorage.preset(selected.id)==preset)
        checkArchive(node)
        val profile=JsonParser.parseString(node.gateway.nativeDispatch(node.master,"GET","/api/profile",null).body).asJsonObject
        return mapOf("fixtureRemoved" to removed,"model" to selected.displayName,"presetUnchanged" to true,
            "contextSize" to preset.contextSize,"maximumTokens" to preset.generation.maximumTokens,
            "thinkingEffort" to profile.get("thinkingEffort").asString,"instructionsEmpty" to profile.get("instructions").asString.isEmpty(),
            "profileNotModified" to true,"nativeArchiveRemoval" to true)
    }
    private fun checkArchive(node: NodeRuntime) {
        val key=node.keys.issue(node.master,nodellm.core.Channel.NATIVE,"default-low-fixture-${java.util.UUID.randomUUID()}",nodellm.core.Scopes.user)
        try {
            val response=node.gateway.dispatch("GET","/api/profile","Bearer ${key.secret}",null)
            check(response.status==200 && JsonParser.parseString(response.body).asJsonObject["thinkingEffort"].asString=="low")
        }finally{node.keys.revoke(node.master,nodellm.core.Channel.NATIVE,key.id);node.keys.forget(node.master,nodellm.core.Channel.NATIVE,key.id)}
        val original=node.gateway.nativeDispatch(node.master,"GET","/api/profile",null).body
        fun call(method: String,path: String,body: String=""): com.google.gson.JsonObject {
            val reply=node.gateway.nativeDispatch(node.master,method,path,if(body.isEmpty())null else "application/json",body.toByteArray())
            check(reply.status in 200..299) { "Fixture request failed: $method $path ${reply.status}" }
            return JsonParser.parseString(reply.body).asJsonObject
        }
        var first: String?=null;var second: String?=null
        try {
            val created=call("POST","/api/chats/archive","""{"title":"Fixture removal native ${java.util.UUID.randomUUID()}"}""")
            first=created["id"].asString
            val appended=call("POST","/api/chats/$first/messages","""{"expectedVersion":${created["version"]},"messages":[{"type":"user","text":"Fixture question"},{"type":"assistant","text":"Fixture answer","complete":true}]}""")
            val removed=call("POST","/api/chats/$first/remove","""{"expectedVersion":${appended["version"]},"index":0}""")
            check(removed["totalMessages"].asInt==0 && removed["contextEdited"].asBoolean)
            check(call("GET","/api/chats/$first/rows/0")["messages"].asJsonArray.size()==0)
            val detached=call("POST","/api/chats/$first/detach","""{"expectedVersion":${removed["version"]}}""")
            check(detached["version"]==removed["version"])
            val local=call("POST","/api/chats/archive","""{"title":"Fixture local detachment ${java.util.UUID.randomUUID()}","contextEdited":true}""")
            second=local["id"].asString;check(call("GET","/api/chats/$second")["contextEdited"].asBoolean)
        } finally {
            for(id in listOfNotNull(first,second))call("DELETE","/api/chats/$id/family")
            check(node.gateway.nativeDispatch(node.master,"GET","/api/profile",null).body==original)
        }
    }
}
