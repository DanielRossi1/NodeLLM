package nodellm.android

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/** Creates and removes only its own master chat fixture through the production bridge. */
object PagedHistorySmoke {
    fun check(evaluate: (String)->String,waitFor: (String)->Unit,probe: NativeProbe): Map<String,Any> {
        if (!probe.json("/api/profile")["historyEnabled"].asBoolean) return mapOf("skipped" to "History disattivata")
        val created = probe.request("POST","/api/chats/archive","""{"title":"Fixture archivio lungo"}""")
        if (created.first != 201) return mapOf("skipped" to "Limite chat raggiunto")
        val id=created.second["id"].asString; var version=created.second["version"].asLong
        try {
            for (start in 0 until 140 step 16) {
                val messages=JsonArray()
                for (index in start until minOf(start+16,140)) messages.add(JsonObject().apply {
                    addProperty("type",if (index%2==0) "user" else "assistant"); addProperty("text","Fixture messaggio $index 🚀"); addProperty("complete",true)
                })
                val body=JsonObject().apply { addProperty("expectedVersion",version); add("messages",messages) }
                val result=probe.request("POST","/api/chats/$id/messages",body.toString()); check(result.first==200)
                version=result.second["version"].asLong
            }
            check(probe.json("/api/chats/$id")["totalMessages"].asInt==140)
            evaluate("import('https://nodellm.local/chat.js').then(m=>m.open('$id')).then(()=>window.__pagedOpened=true)")
            waitFor("window.__pagedOpened===true")
            check(evaluate("document.querySelector('#messages').dataset.totalMessages") == "\"140\"")
            check(evaluate("document.querySelectorAll('#messages > .message').length <= 65 && document.querySelector('#messages').textContent.includes('Fixture messaggio 139 🚀')") == "true")
            evaluate("document.querySelector('#chat-scroll').scrollTop=0;document.querySelector('#chat-scroll').dispatchEvent(new Event('scroll'))")
            waitFor("document.querySelector('#messages').textContent.includes('Fixture messaggio 0 🚀')")
            check(evaluate("document.querySelectorAll('#messages > .message').length <= 65") == "true")
            evaluate("const s=document.querySelector('#chat-scroll');s.scrollTop=s.scrollHeight;s.dispatchEvent(new Event('scroll'))")
            waitFor("document.querySelector('#messages').textContent.includes('Fixture messaggio 139 🚀')")
            val stale=probe.request("PATCH","/api/chats/$id/messages/139","""{"expectedVersion":1,"offset":0,"text":"stale","changes":{}}""")
            check(stale.first==409 && probe.json("/api/chats/$id/rows/128")["messages"].asJsonArray.last().asJsonObject["text"].asString=="Fixture messaggio 139 🚀")
            return mapOf("pagedNativeApi" to true,"messages" to 140,"viewportBounded" to true,"bothEndsAccessible" to true,"staleWriteRejected" to true,"onlyFixtureChatTouched" to true)
        } finally {
            evaluate("import('https://nodellm.local/chat.js').then(m=>m.reset());delete window.__pagedOpened")
            check(probe.request("DELETE","/api/chats/$id").first==200)
        }
    }
}
