package nodellm.gateway

import nodellm.core.*
import java.util.UUID

/** The slider routes: master-only context-choice, Load with and without a chosen context, strict body fields. */
fun main() {
    val id = UUID.randomUUID().toString(); val calls = mutableListOf<String>()
    val repository = object : ModelRepository {
        override fun library(): Map<String, Any?> = emptyMap()
        override fun search(query: String): Any = error("Unexpected call")
        override fun variants(repository: String): Any = error("Unexpected call")
        override fun download(repository: String, revision: String, path: String): Any = error("Unexpected call")
        override fun pauseDownload(): Any = error("Unexpected call")
        override fun resumeDownload(): Any = error("Unexpected call")
        override fun cancelDownload(): Any = error("Unexpected call")
        override fun unload() = error("Unexpected call")
        override fun remove(id: String) = error("Unexpected call")
        override fun contextChoice(id: String): Any = mapOf("minimum" to 2048, "rows" to emptyList<Any>()).also { calls += "choice" }
        override fun loadWithContext(id: String, contextSize: Int) { calls += "load:$contextSize" }
        override fun load(id: String) { calls += "load" }
    }
    val control = object : NodeControl by FakeControl() { override val modelRepository = repository }
    val keys = KeyRegistry(); val master = Identity("master", "native", Role.MASTER, Scopes.user); val queue = QueuePolicy()
    val client = keys.issue(master, Channel.NATIVE, "client", Scopes.user)
    JobEngine(PriorityScheduler(queue), null).use { engine ->
        val gateway = Gateway(keys, engine, admin = AdminRoutes(keys, engine, queue, ToolPolicy(), control), limiter = RequestRateLimiter.unlimited())
        fun post(body: String) = gateway.nativeDispatch(master, "POST", "/api/admin/models/$id/load", "application/json", body.toByteArray())
        check(gateway.nativeDispatch(master, "GET", "/api/admin/models/$id/context-choice", null).status == 200 && calls == listOf("choice"))
        check(gateway.dispatch("GET", "/api/admin/models/$id/context-choice", "Bearer ${client.secret}", null).status == 403) { "clients cannot read the slider data" }
        check(post("{}").status == 202 && post("""{"contextSize":6144}""").status == 202 && calls == listOf("choice", "load", "load:6144")) { "$calls" }
        check(post("""{"contextSize":"big"}""").status == 400 && post("""{"contextSize":4096,"x":1}""").status == 400)
        val denied = gateway.dispatch("POST", "/api/admin/models/$id/load", "Bearer ${client.secret}", "application/json", """{"contextSize":4096}""".toByteArray())
        check(denied.status == 403 && calls.size == 3) { "clients cannot load: ${denied.status}" }
    }
    println("Context choice route checks passed: master-only slider data, Load with and without a chosen context, strict fields")
}
