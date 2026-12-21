package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

/** Regression: a rejected client key names the field and the rule; priority accepts any letter case and refuses numbers by name. */
fun main() {
    val master = Identity("master", "native-master", Role.MASTER, Scopes.user)
    val keys = KeyRegistry()
    val queue = QueuePolicy(keys::priority, persist = { })
    val tools = ToolPolicy()
    JobEngine(PriorityScheduler(queue), null).use { engine ->
        val gateway = Gateway(keys, engine, admin = AdminRoutes(keys, engine, queue, tools, FakeControl()), limiter = RequestRateLimiter.unlimited())
        fun native(method: String, path: String, body: String = "") = gateway.nativeDispatch(master, method, path, "application/json", body.toByteArray())
        fun json(reply: Reply) = JsonParser.parseString(reply.body).asJsonObject
        fun rejected(reply: Reply, field: String?, message: String? = null) {
            check(reply.status == 400) { "expected 400, got ${reply.status}: ${reply.body}" }
            val body = json(reply)
            check(body.get("code").asString == "INVALID_SETTINGS") { reply.body }
            check(body.get("error").asJsonObject.get("code").asString == "INVALID_SETTINGS") { reply.body }
            if (field == null) check(!body.has("field")) { reply.body }
            else {
                check(body.get("field").asString == field) { reply.body }
                check(body.getAsJsonObject("error").get("field").asString == field) { reply.body }
            }
            if (message != null) check(body.get("message").asString.contains(message)) { reply.body }
            check(!body.get("message").asString.contains("highlighted")) { "generic text is not allowed: ${reply.body}" }
        }
        val complete = """"maximumTokens":256,"dailyTokenLimit":1000,"expiresAt":0"""

        rejected(native("POST", "/api/admin/clients", """{"userId":"anna","priority":"HIGH","maximumTokens":256,"dailyTokenLimit":1000}"""), "expiresAt", "expiresAt")
        rejected(native("POST", "/api/admin/clients", """{"userId":"anna","priority":"HIGH","expiresAt":null,"maximumTokens":256,"dailyTokenLimit":1000}"""), "expiresAt", "is required")
        rejected(native("POST", "/api/admin/clients", """{"userId":"anna","priority":50,$complete}"""), "priority", "LOW, NORMAL or HIGH")
        rejected(native("POST", "/api/admin/clients", """{"userId":"anna","priority":"URGENT",$complete}"""), "priority", "Letter case does not matter")
        rejected(native("POST", "/api/admin/clients", """{"userId":"anna",$complete}"""), "priority", "is required")
        rejected(native("POST", "/api/admin/clients", """{"userId":"anna","priority":"HIGH","maximumTokens":0,"dailyTokenLimit":1000,"expiresAt":0}"""), "maximumTokens", "between 1 and 2048")
        rejected(native("POST", "/api/admin/clients", """{"userId":"anna","priority":"HIGH","maximumTokens":256,"expiresAt":0}"""), "dailyTokenLimit", "is required")
        rejected(native("POST", "/api/admin/clients", """{"userId":"anna","priority":"HIGH","maximumTokens":256,"dailyTokenLimit":1000,"expiresAt":-5}"""), "expiresAt", "0 or a Unix time")
        rejected(native("POST", "/api/admin/clients", """{"userId":"anna","priority":"HIGH","maximumTokens":256,"dailyTokenLimit":1000,"expiresAt":0,"colour":"red"}"""), "colour", "Unsupported field")
        rejected(native("POST", "/api/admin/clients", """{"priority":"HIGH",$complete}"""), "userId", "is required")
        rejected(native("POST", "/api/admin/clients", """{"userId":"anna","priority":"HIGH",$complete}""".replace("anna", "x".repeat(65))), "userId", "at most 64")
        rejected(native("POST", "/api/admin/clients", "not json"), null)
        check(json(native("GET", "/api/admin/clients")).getAsJsonArray("clients").size() == 0) { "rejected requests create no key" }

        val created = native("POST", "/api/admin/clients", """{"userId":"lower","priority":"high",$complete}""")
        check(created.status == 201) { created.body }
        val id = json(created).get("id").asString
        check(json(native("GET", "/api/admin/clients")).getAsJsonArray("clients").single().asJsonObject.get("level").asString == "HIGH")

        rejected(native("PATCH", "/api/admin/clients/$id", """{"priority":"HIGH","maximumTokens":256,"dailyTokenLimit":1000}"""), "expiresAt", "expiresAt")
        rejected(native("PATCH", "/api/admin/clients/$id", """{"priority":"low","maximumTokens":256,"dailyTokenLimit":1000,"expiresAt":"never"}"""), "expiresAt", "whole number")
        check(native("PATCH", "/api/admin/clients/$id", """{"priority":"low",$complete}""").status == 200)
        check(json(native("GET", "/api/admin/clients")).getAsJsonArray("clients").single().asJsonObject.get("level").asString == "LOW")
    }
    println("Client key field checks passed: rejected keys name the field and rule; priority is case-insensitive and refuses numbers")
}
