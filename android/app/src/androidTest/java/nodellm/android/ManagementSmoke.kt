package nodellm.android

import com.google.gson.JsonParser
import nodellm.core.*

object ManagementSmoke {
    fun check(node: NodeRuntime): Map<String, Any> {
        fun admin(method: String, path: String, body: String = "") =
            node.gateway.nativeDispatch(node.master, method, path, "application/json", body.toByteArray())
        val before = node.keys.list(node.master, Channel.NATIVE).size
        val create = admin("POST", "/api/admin/clients", """{"userId":"management-smoke","priority":"HIGH","maximumTokens":16,"dailyTokenLimit":32,"expiresAt":0}""")
        check(create.status == 201)
        val issued = JsonParser.parseString(create.body).asJsonObject
        val id = issued.get("id").asString
        val secret = issued.get("secret").asString
        try {
            val client = node.keys.authenticate(secret)!!
            check(client.role == Role.USER)
            fun request(method: String, path: String, body: String = "") = node.gateway.dispatch(method, path,
                "Bearer $secret", "application/json", body.toByteArray())
            check(request("PATCH", "/api/profile", """{"thinkingEffort":"high"}""").status == 200)
            check(request("GET", "/api/profile").body.contains("high"))
            val chat = request("POST", "/api/chats", """{"title":"Smoke chat","messages":[{"type":"user","text":"test"}]}""")
            check(chat.status == 201)
            val chatId = JsonParser.parseString(chat.body).asJsonObject.get("id").asString
            check(request("GET", "/api/chats/$chatId").status == 200)
            check(node.gateway.nativeDispatch(node.master, "GET", "/api/chats/$chatId", null).status == 404)
            check(request("DELETE", "/api/chats/$chatId").status == 200)

            check(node.gateway.dispatch("GET", "/api/admin/clients", "Bearer $secret", null).status == 403)
            check(node.gateway.dispatch("GET", "/api/status", "Bearer $secret", null).status == 403)
            check(!node.gateway.dispatch("GET", "/api/capabilities", "Bearer $secret", null).body.contains("processRss"))
            check(admin("GET", "/api/admin/clients").body.contains(id))
            check(node.keys.priority(id) == PriorityLevel.HIGH)
            for (path in listOf("/api/admin/node", "/api/admin/queue", "/api/admin/engine", "/api/admin/model/pick"))
                check(node.gateway.dispatch("PUT", path, "Bearer $secret", "application/json", "{}".toByteArray()).status == 403) { "Client reached $path" }
            check(node.keys.details(node.master, Channel.NATIVE).first { it.first.clientId == id }.second.createdAt > 0)
            node.keys.reserve(client, 16).finish(GenerationOutcome(FinishReason.STOP, 3, 5))
            check(node.keys.details(node.master, Channel.NATIVE).first { it.first.clientId == id }.second.usedTokens == 5L)
            val updated = admin("PATCH", "/api/admin/clients/$id", """{"priority":"LOW","maximumTokens":8,"dailyTokenLimit":10,"expiresAt":0}""")
            check(updated.status == 200)
            check(runCatching { node.keys.reserve(client, 9) }.exceptionOrNull() is UsageLimit)
            val restored = KeyStorage(node.context).registry()
            check(restored.authenticate(secret) != null)
            check(restored.details(node.master, Channel.NATIVE).first { it.first.clientId == id }.second.maximumTokens == 8)
            check(restored.priority(id) == PriorityLevel.LOW)
            check(admin("GET", "/api/admin/queue").status == 200)
            val nodeState = JsonParser.parseString(admin("GET", "/api/admin/node").body).asJsonObject
            check(nodeState["port"].asInt == node.serverPort && nodeState.has("fingerprint") && !nodeState.toString().contains("brave"))
            // Lifecycle: suspension blocks HTTP at once, resume restores it, revocation stays in the history.
            check(admin("POST", "/api/admin/clients/$id/suspend").status == 200)
            check(request("GET", "/api/profile").status == 401 && node.keys.status(client) == KeyStatus.SUSPENDED)
            check(admin("POST", "/api/admin/clients/$id/resume").status == 200 && request("GET", "/api/profile").status == 200)
            check(request("POST", "/api/admin/clients/$id/resume").status == 403)
            check(admin("DELETE", "/api/admin/clients/$id").status == 200 && request("GET", "/api/profile").status == 401)
            check(admin("GET", "/api/admin/clients").body.contains("\"status\":\"REVOKED\""))
            check(admin("POST", "/api/admin/clients/$id/resume").status == 409)
            check(KeyStorage(node.context).registry().status(client) == KeyStatus.REVOKED)
        } finally { admin("POST", "/api/admin/clients/$id/forget") }
        check(node.keys.authenticate(secret) == null)
        check(node.keys.list(node.master, Channel.NATIVE).size == before)
        return mapOf("nativeManagement" to true, "remoteStatusDenied" to true, "metadataAndLimitsPersisted" to true,
            "tokenQuotaEnforced" to true, "priorityLevelsPersisted" to true, "adminRoutesNativeOnly" to true, "suspendResume" to true, "revocationHistory" to true, "testClientForgotten" to true)
    }
}
