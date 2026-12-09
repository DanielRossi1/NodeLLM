package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*
import java.util.UUID

fun kvCacheRouteChecks() {
    val id=UUID.randomUUID().toString();var preset=ModelPreset();var previews=0
    val repository=object:ModelRepository {
        override fun library()=emptyMap<String,Any?>()
        override fun preset(id:String)=preset
        override fun savePreset(id:String,p:nodellm.core.ModelPreset){preset=p}
        override fun memory(id:String,context:Int,cache:nodellm.core.KvFormat,streaming:Boolean):Any { previews++;return mapOf("kvCache" to cache.key.name,"kvValueCache" to cache.value.name,"contextSize" to context) }
        override fun kvFormats(id:String,context:Int):Any=mapOf("context" to context,"formats" to emptyList<Any>())
        override fun search(query:String):Any=error("Unexpected")
        override fun variants(repository:String):Any=error("Unexpected")
        override fun download(repository:String,revision:String,path:String):Any=error("Unexpected")
        override fun pauseDownload():Any=error("Unexpected")
        override fun resumeDownload():Any=error("Unexpected")
        override fun cancelDownload():Any=error("Unexpected")
        override fun load(id:String)=error("Unexpected")
        override fun unload()=error("Unexpected")
        override fun remove(id:String)=error("Unexpected")
    }
    val control=object:NodeControl by FakeControl(){override val modelRepository=repository}
    val keys=KeyRegistry();val master=Identity("master","native",Role.MASTER,Scopes.user)
    val issued=keys.issue(master,Channel.NATIVE,"client",Scopes.user);val policy=QueuePolicy()
    JobEngine(PriorityScheduler(policy),null).use { engine ->
        val gateway=Gateway(keys,engine,admin=AdminRoutes(keys,engine,policy,ToolPolicy(),control), limiter = RequestRateLimiter.unlimited())
        fun native(path:String,body:String,method:String="POST")=gateway.nativeDispatch(master,method,path,"application/json",body.toByteArray())
        val path="/api/admin/models/$id/memory"
        for(cache in KvCacheMode.entries)check(native(path,"""{"contextSize":2048,"kvCache":"${cache.name}"}""").status==200)
        check(previews==KvCacheMode.entries.size)
        for(body in listOf("""{"contextSize":1,"kvCache":"F16"}""","""{"contextSize":2048,"kvCache":"bogus"}""",
            """{"contextSize":2048.5,"kvCache":"F16"}""","""{"contextSize":2048,"kvCache":"F16","extra":true}"""))check(native(path,body).status==400)
        check(previews==KvCacheMode.entries.size)
        val formats="/api/admin/models/$id/kv-formats"
        check(native(formats,"""{"contextSize":2048}""").status==200 && native(formats,"""{"contextSize":1}""").status==400 && native(formats,"{}").status==400)
        check(gateway.dispatch("POST",formats,"Bearer ${issued.secret}","application/json","""{"contextSize":2048}""".toByteArray()).status==403)
        check(gateway.dispatch("POST",path,"Bearer ${issued.secret}","application/json","{}".toByteArray()).status==403)
        val legacy="""{"contextSize":2048,"threads":4,"systemPrompt":"saved","generation":{"maximumTokens":512}}"""
        check(native("/api/admin/models/$id/preset",legacy,"PUT").status==200 && preset.kvCache==KvCacheMode.F16)
        val data=JsonParser.parseString(legacy).asJsonObject.apply { addProperty("kvCache","Q8_0") }
        check(native("/api/admin/models/$id/preset",data.toString(),"PUT").status==200 && preset.kvCache==KvCacheMode.Q8_0)
        data.addProperty("kvCache",false);check(native("/api/admin/models/$id/preset",data.toString(),"PUT").status==400)
        check(preset.kvCache==KvCacheMode.Q8_0 && !preset.automatic)
        data.addProperty("kvCache","F16");data.addProperty("automatic",true)
        check(native("/api/admin/models/$id/preset",data.toString(),"PUT").status==200 && preset.automatic)
        data.addProperty("automatic","yes");check(native("/api/admin/models/$id/preset",data.toString(),"PUT").status==400 && preset.automatic)
    }
    println("KV route checks passed: master-only previews, strict formats/fields, legacy PUT, saved cache precision and automatic limits flag")
}
