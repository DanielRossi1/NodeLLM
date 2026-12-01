package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*
import java.io.File
import java.nio.file.Files
import java.util.UUID

fun modelStorageRouteChecks() {
    val root=Files.createTempDirectory("model-route-storage").toFile()
    try {
        val registry=ModelRegistry(root);File(root,"library.json").writeText("{broken")
        val presets=ModelPresets(root);val id=UUID.randomUUID().toString();File(root,"$id.json").writeText("null")
        val repository=object:ModelRepository {
            override fun library():Map<String,Any?> = mapOf("models" to registry.list())
            override fun preset(id:String)=presets.get(id,ModelPreset())
            override fun search(query:String):Any=error("Unexpected call")
            override fun variants(repository:String):Any=error("Unexpected call")
            override fun download(repository:String,revision:String,path:String):Any=error("Unexpected call")
            override fun pauseDownload():Any=error("Unexpected call")
            override fun resumeDownload():Any=error("Unexpected call")
            override fun cancelDownload():Any=error("Unexpected call")
            override fun load(id:String)=error("Unexpected call")
            override fun unload()=error("Unexpected call")
            override fun remove(id:String)=error("Unexpected call")
        }
        val control=object:NodeControl by FakeControl() { override val modelRepository=repository }
        val keys=KeyRegistry();val master=Identity("master","native",Role.MASTER,Scopes.user)
        val key=keys.issue(master,Channel.NATIVE,"client",Scopes.user);val queue=QueuePolicy()
        JobEngine(PriorityScheduler(queue),null).use { engine ->
            val gateway=Gateway(keys,engine,admin=AdminRoutes(keys,engine,queue,ToolPolicy(),control), limiter = RequestRateLimiter.unlimited())
            for(path in listOf("/api/admin/models","/api/admin/models/$id/preset")) {
                val reply=gateway.nativeDispatch(master,"GET",path,null)
                check(reply.status==503 && JsonParser.parseString(reply.body).asJsonObject["code"].asString=="MODEL_STORAGE_UNAVAILABLE")
                check(reply.body.contains("preserved") && !reply.body.contains(root.absolutePath))
                check(gateway.dispatch("GET",path,"Bearer ${key.secret}",null).status==403)
            }
            val invalid="""{"repository":"test","revision":"test","path":"model.gguf","contextSize":1}""".toByteArray()
            check(gateway.nativeDispatch(master,"POST","/api/admin/models/estimate","application/json",invalid).status==400)
            check(gateway.dispatch("GET","/api/session","Bearer ${key.secret}",null).status==200)
            check(File(root,"library.json").readText()=="{broken" && File(root,"$id.json").readText()=="null")
        }
        println("Model storage route checks passed: native503 diagnostics, client403, input400 and unrelated routes remain available")
    } finally { root.deleteRecursively() }
}
