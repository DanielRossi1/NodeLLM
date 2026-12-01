package nodellm.gateway

import nodellm.core.*

/** Regression (18 October): Stop node and the battery exemption are native master actions only. */
private class BackgroundControl : NodeControl {
    val calls = mutableListOf<String>()
    override fun snapshot() = mapOf("model" to "fixture", "batteryUnrestricted" to false)
    override fun configureEngine(contextSize: Int, threads: Int) { calls += "engine" }
    override fun setSystemPrompt(prompt: String) { calls += "prompt" }
    override fun setPort(port: Int) { calls += "port" }
    override fun setSearchKey(secret: String) { calls += "search" }
    override fun pickModel() { calls += "pick" }
    override fun reloadModel() { calls += "reload" }
    override fun stopNode() { calls += "stop" }
    override fun requestBackgroundExemption() { calls += "battery" }
}

fun main() {
    val master = Identity("master", "native-master", Role.MASTER, Scopes.user)
    val keys = KeyRegistry(); val control = BackgroundControl(); val queue = QueuePolicy(keys::priority)
    JobEngine(PriorityScheduler(queue), null).use { engine ->
        val gateway = Gateway(keys, engine, admin = AdminRoutes(keys, engine, queue, ToolPolicy(), control), limiter = RequestRateLimiter.unlimited())
        fun native(method: String, path: String, body: String = "{}") = gateway.nativeDispatch(master, method, path, "application/json", body.toByteArray())
        val issued = native("POST", "/api/admin/clients", """{"userId":"lan-client","priority":"HIGH","maximumTokens":256,"dailyTokenLimit":1000,"expiresAt":0}""")
        check(issued.status == 201) { issued.body }
        val secret = com.google.gson.JsonParser.parseString(issued.body).asJsonObject["secret"].asString
        // LAN and API clients, even HIGH priority, are refused before NodeControl: they can never stop the phone's node.
        for (path in listOf("/api/admin/node/stop", "/api/admin/node/background")) for (method in listOf("POST", "GET", "PUT"))
            check(gateway.dispatch(method, path, "Bearer $secret", "application/json", "{}".toByteArray()).status == 403) { "$method $path" }
        check(gateway.dispatch("POST", "/api/admin/node/stop", null, "application/json", "{}".toByteArray()).status in setOf(401, 403))
        check(control.calls.isEmpty()) { "clients reached NodeControl: ${control.calls}" }
        // Strict body: unknown fields are refused and nothing is stopped.
        check(native("POST", "/api/admin/node/stop", """{"force":true}""").status == 400 && control.calls.isEmpty())
        // The phone master: one call per request; the snapshot reports the battery state for Administration.
        check(native("POST", "/api/admin/node/stop").status == 202 && control.calls == listOf("stop"))
        check(native("POST", "/api/admin/node/background").status == 200 && control.calls == listOf("stop", "battery"))
        check(native("GET", "/api/admin/node").body.contains("\"batteryUnrestricted\":false"))
    }
    println("Background route checks passed: client 403 before NodeControl, strict body, master stop and battery exemption, snapshot state")
}
