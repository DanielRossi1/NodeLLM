package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

/** The read-only language list for any signed-in user: public fields only, enabled languages only, no broker needed. */
fun main() {
    val user = Identity("user-1", "lan", Role.USER, setOf("jobs:read"))
    val reply = SandboxRoutes.reply("GET")
    check(reply.status == 200) { reply.body }
    val languages = JsonParser.parseString(reply.body).asJsonObject.getAsJsonArray("languages").map { it.asJsonObject }
    check(languages.map { it.get("id").asString } == listOf("javascript", "python", "lua", "sql")) { reply.body }
    val lua = languages.first { it.get("id").asString == "lua" }
    check(lua.getAsJsonArray("extensions").map { it.asString } == listOf("lua") && lua.get("runtime").asString == "Lua 5.4.9") { lua.toString() }
    check(lua.get("label").asString == "Lua") { lua.toString() }
    val hidden = setOf("enabled", "available", "compiled", "aliases", "note", "timeoutMs", "memoryBytes", "outputBytes", "sourceBytes")
    check(languages.all { it.keySet().none { key -> key in hidden } && it.keySet() == setOf("id", "label", "runtime", "extensions") }) { "admin fields leaked: ${reply.body}" }

    // The served list follows the master's switches, so a disabled language is not offered to any client.
    SandboxLanguages.setEnabled("python", false)
    val afterDisable = JsonParser.parseString(SandboxRoutes.reply("GET").body).asJsonObject.getAsJsonArray("languages").map { it.asJsonObject.get("id").asString }
    check(afterDisable == listOf("javascript", "lua", "sql")) { afterDisable.toString() }
    SandboxLanguages.setEnabled("python", true)

    check(SandboxRoutes.reply("POST").status == 405) { "only GET is served" }
    // The list is served through ToolRoutes even when no tool broker is configured, and to a non-master user.
    val routed = ToolRoutes(null).handle(user, false, "GET", SandboxRoutes.PATH, null, ByteArray(0))
    check(routed?.status == 200 && routed.body.contains("\"javascript\"")) { routed?.body ?: "not routed" }
    check(ToolRoutes(null).handle(user, false, "GET", "/api/tools/runs/x", null, ByteArray(0))?.status == 503) { "tool routes keep their broker requirement" }
    println("Sandbox route checks passed: public fields only, enabled languages only, GET only, served without a broker")
}
