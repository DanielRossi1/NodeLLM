package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

internal class FakeControl : NodeControl {
    val calls = mutableListOf<String>()
    var busy = false
    override fun snapshot() = mapOf("model" to "fixture", "searchConfigured" to calls.any { it.startsWith("search:") && it != "search:" })
    override fun configureEngine(contextSize: Int, threads: Int) { if (busy) throw NodeBusy("Attendi la fine dei lavori."); calls += "engine:$contextSize:$threads" }
    override fun setSystemPrompt(prompt: String) { calls += "prompt:${prompt.length}" }
    override fun setPort(port: Int) { calls += "port:$port" }
    override fun setSearchKey(secret: String) { calls += "search:$secret" }
    override fun pickModel() { calls += "pick" }
    override fun reloadModel() { calls += "reload" }
    override fun setParallelRequests(value: Int) { if (busy) throw NodeBusy("Wait for running requests."); calls += "parallel:$value" }
    override fun setInferenceDevice(device: String) { if (busy) throw NodeBusy("Wait for running requests."); calls += "device:$device" }
    override fun runGpuSelfTest() { calls += "selftest" }
    override fun setModelLimit(bytes: Long) { calls += "limit:$bytes" }
}

/** Administration exists only on the native channel; HTTP keys never reach NodeControl. */
fun main() {
    check(AdminRoutes.managedTools.containsAll(listOf("web.fetch", "user.ask", "documents.read")))
    kvCacheRouteChecks()
    modelStorageRouteChecks()
    val master = Identity("master", "native-master", Role.MASTER, Scopes.user)
    val keys = KeyRegistry()
    var savedLevels = emptyMap<String, PriorityLevel>()
    val queue = QueuePolicy(keys::priority, persist = { savedLevels = it })
    val tools = ToolPolicy()
    val control = FakeControl()
    JobEngine(PriorityScheduler(queue), null).use { engine ->
        val gateway = Gateway(keys, engine, admin = AdminRoutes(keys, engine, queue, tools, control), limiter = RequestRateLimiter.unlimited())
        fun native(method: String, path: String, body: String = "") =
            gateway.nativeDispatch(master, method, path, "application/json", body.toByteArray())
        fun json(reply: Reply) = JsonParser.parseString(reply.body).asJsonObject
        val created = native("POST", "/api/admin/clients", """{"userId":"anna","priority":"HIGH","maximumTokens":256,"dailyTokenLimit":1000,"expiresAt":0}""")
        check(created.status == 201) { created.body }
        val secret = json(created).get("secret").asString
        val id = json(created).get("id").asString
        check(keys.priority(id) == PriorityLevel.HIGH)
        for (path in listOf("/api/admin/node", "/api/admin/clients", "/api/admin/queue", "/api/admin/engine", "/api/admin/model/pick", "/api/admin/parallel", "/api/admin/inference-device")) {
            for (method in listOf("GET", "POST", "PUT")) {
                val reply = gateway.dispatch(method, path, "Bearer $secret", "application/json", "{}".toByteArray())
                check(reply.status == 403) { "$method $path leaked admin: ${reply.status}" }
            }
        }
        check(control.calls.isEmpty())
        for (action in listOf("suspend", "resume", "forget"))
            check(gateway.dispatch("POST", "/api/admin/clients/$id/$action", "Bearer $secret", "application/json", ByteArray(0)).status == 403)
        fun profile() = gateway.dispatch("GET", "/api/profile", "Bearer $secret", null).status
        val allowed = profile(); check(allowed != 401)
        check(native("POST", "/api/admin/clients/$id/suspend").status == 200 && profile() == 401)
        fun code(token: String) = json(gateway.dispatch("GET", "/api/profile", "Bearer $token", null)).get("code").asString
        check(code(secret) == "KEY_SUSPENDED")
        // A wrong secret for the same key ID must not learn the key's state.
        val forged = secret.dropLast(4) + if (secret.endsWith("AAAA")) "BBBB" else "AAAA"
        for (token in listOf(forged, "$id.x", "garbage")) check(code(token) == "UNAUTHORIZED") { token }
        check(gateway.rejection("Bearer $forged")?.status == 401 && gateway.rejection(null)?.status == 401)
        check(json(native("GET", "/api/admin/clients")).getAsJsonArray("clients")[0].asJsonObject["status"].asString == "SUSPENDED")
        check(native("POST", "/api/admin/clients/$id/resume").status == 200 && profile() == allowed)
        check(native("POST", "/api/admin/clients/$id/unknown").status == 404)
        check(native("POST", "/api/admin/clients/missing/forget").status == 404)
        check(native("PATCH", "/api/admin/clients/$id", """{"priority":"LOW","maximumTokens":256,"dailyTokenLimit":1000,"expiresAt":0}""").status == 200)
        check(keys.priority(id) == PriorityLevel.LOW)
        check(native("PATCH", "/api/admin/clients/$id", """{"priority":"40","maximumTokens":256,"dailyTokenLimit":1000,"expiresAt":0}""").status == 400)
        check(native("POST", "/api/admin/clients", """{"userId":"master","priority":"HIGH","maximumTokens":256,"dailyTokenLimit":1000,"expiresAt":0}""").status == 400)
        check(native("PUT", "/api/admin/priorities/chat.completions", """{"level":"HIGH"}""").status == 200)
        check(savedLevels == mapOf(Endpoints.CHAT_COMPLETIONS to PriorityLevel.HIGH))
        check(native("PUT", "/api/admin/priorities/unknown", """{"level":"HIGH"}""").status == 400)
        check(native("PUT", "/api/admin/tool-policy/code.run", """{"decision":"ALLOW"}""").status == 200)
        check(native("PUT", "/api/admin/tool-policy/knowledge.search", """{"decision":"DENY"}""").status == 200) { "knowledge.search is manageable" }
        check(native("PUT", "/api/admin/tool-policy/project.list_files", """{"decision":"DENY"}""").status == 200) { "project.list_files is manageable" }
        check(native("PUT", "/api/admin/tool-policy/shell.exec", """{"decision":"ALLOW"}""").status == 400)
        check(native("PUT", "/api/admin/engine", """{"contextSize":4096,"threads":4}""").status == 200)
        check(native("PUT", "/api/admin/engine", """{"contextSize":99999,"threads":4}""").status == 400)
        check(native("PUT", "/api/admin/engine", """{"contextSize":4096,"threads":4,"extra":1}""").status == 400)
        check(native("PUT", "/api/admin/parallel", """{"parallelRequests":3}""").status == 200 && "parallel:3" in control.calls)
        for (bad in listOf("""{"parallelRequests":0}""", """{"parallelRequests":5}""", """{"parallelRequests":"2"}""", "{}"))
            check(native("PUT", "/api/admin/parallel", bad).status == 400) { bad }
        check(native("PUT", "/api/admin/inference-device", """{"device":"gpu"}""").status == 200 && "device:gpu" in control.calls)
        for (bad in listOf("""{"device":"npu"}""", """{"device":1}""", "{}", """{"device":"cpu","extra":1}"""))
            check(native("PUT", "/api/admin/inference-device", bad).status == 400) { bad }
        check(native("POST", "/api/admin/inference-device/selftest", "{}").status == 202 && "selftest" in control.calls)
        check(native("POST", "/api/admin/inference-device/selftest", """{"x":1}""").status == 400)
        control.busy = true
        check(native("PUT", "/api/admin/inference-device", """{"device":"cpu"}""").status == 409)
        check(native("PUT", "/api/admin/engine", """{"contextSize":2048,"threads":2}""").status == 409)
        check(native("PUT", "/api/admin/parallel", """{"parallelRequests":2}""").status == 409)
        check(native("PUT", "/api/admin/port", """{"port":80}""").status == 400)
        check(native("PUT", "/api/admin/port", """{"port":8444}""").status == 200)
        check(native("PUT", "/api/admin/search-key", """{"secret":"  provider-token  "}""").status == 200)
        check(native("PUT", "/api/admin/model-limit", """{"maximumBytes":2048}""").status == 200 && "limit:2048" in control.calls)
        // Fractional, overflowing, non-numeric and extra-field values are invalid input (400), never storage failures (503).
        for (bad in listOf("""{"maximumBytes":1.5}""", """{"maximumBytes":1e30}""", """{"maximumBytes":"2048"}""", """{"maximumBytes":2048,"extra":1}""", "{}"))
            check(native("PUT", "/api/admin/model-limit", bad).status == 400) { "model-limit $bad: ${native("PUT", "/api/admin/model-limit", bad).body}" }
        check(native("POST", "/api/admin/model/pick", "{}").status == 202)
        val node = native("GET", "/api/admin/node")
        check(node.status == 200 && !node.body.contains("provider-token")) { node.body }
        check(json(node).getAsJsonObject("toolRules").get("code.run").asString == "ALLOW")
        check(json(node).getAsJsonObject("endpoints").get("chat").asString == "NORMAL")
        check(control.calls == listOf("engine:4096:4", "parallel:3", "device:gpu", "selftest", "port:8444", "search:provider-token", "limit:2048", "pick")){ control.calls.toString() }
        check(json(native("GET", "/api/admin/clients")).getAsJsonArray("clients").single().asJsonObject.get("level").asString == "LOW")
        check(native("DELETE", "/api/admin/clients/$id").status == 200 && keys.authenticate(secret) == null)
        check(json(native("GET", "/api/admin/clients")).getAsJsonArray("clients").single().asJsonObject["status"].asString == "REVOKED")
        check(code(secret) == "KEY_REVOKED" && code(forged) == "UNAUTHORIZED")
        check(native("POST", "/api/admin/clients/$id/resume").status == 409)
        check(native("POST", "/api/admin/clients/$id/forget").status == 200 && keys.list(master, Channel.NATIVE).isEmpty())
        val runtimeWithout = Gateway(keys, engine, limiter = RequestRateLimiter.unlimited())
        check(runtimeWithout.nativeDispatch(master, "GET", "/api/admin/node", null).status == 503)
    }
    println("Admin checks passed: native-only routes, HTTP 403 before NodeControl, client levels, suspend/resume/revocation history/forget, inactive-key reasons only for the right secret, endpoint persistence, strict fields, busy conflicts, write-only secrets")
}
