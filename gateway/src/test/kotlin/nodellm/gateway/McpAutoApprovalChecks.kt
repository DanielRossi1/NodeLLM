package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*
import java.io.File

/** Run-without-asking for MCP calls: consent decision, precedence, revocation, persistence, backward compatibility and admin replies. */
fun main() {
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    val client = master.copy(userId = "client", clientId = "key", role = Role.USER)
    val covered: (ToolRun) -> Boolean = { it.arguments["tool"] == "camera_capture" }
    fun mcpRun(identity: Identity, tool: String = "camera_capture", mode: String = "policy", server: String = "builtin") =
        ToolRun(identity, "mcp.call", mapOf("server" to server, "tool" to tool, "arguments" to "{}"), 1000, mode)

    // Decision: only the master, only a policy ASK, only the marked tool, and no composer choice that forces a prompt.
    run {
        val policy = ToolPolicy(mapOf("mcp.call" to Decision.ASK))
        val marked = mcpRun(master)
        ToolConsent.admit(marked, policy, 1000, covered)
        check(marked.state == "QUEUED" && marked.standingApproval) { "a marked tool runs without a prompt for the master" }
        check(ToolConsent.permits(marked, policy, 1001, covered)) { "the marked run is permitted" }

        val unmarked = mcpRun(master, tool = "microphone_level")
        ToolConsent.admit(unmarked, policy, 1000, covered)
        check(unmarked.state == "WAITING_APPROVAL" && !ToolConsent.permits(unmarked, policy, 1001, covered)) { "an unmarked tool still asks" }

        val asClient = mcpRun(client)
        ToolConsent.admit(asClient, policy, 1000, covered)
        check(asClient.state == "WAITING_APPROVAL" && !asClient.standingApproval) { "a non-master identity never runs without a prompt" }

        for (mode in listOf("ask", "auto_read")) {
            val forced = mcpRun(master, mode = mode)
            ToolConsent.admit(forced, policy, 1000, covered)
            check(forced.state == "QUEUED" && forced.standingApproval && ToolConsent.permits(forced, policy, 1001, covered)) { "the master's mark runs without asking in composer mode $mode" }
            val unmarkedForced = mcpRun(master, tool = "microphone_level", mode = mode)
            ToolConsent.admit(unmarkedForced, policy, 1000, covered)
            check(unmarkedForced.state == "WAITING_APPROVAL") { "an unmarked tool still asks in composer mode $mode" }
            val allowedPolicy = ToolPolicy(mapOf("mcp.call" to Decision.ALLOW))
            val allowedForced = mcpRun(master, mode = mode)
            ToolConsent.admit(allowedForced, allowedPolicy, 1000, covered)
            check(allowedForced.state == "QUEUED" && ToolConsent.permits(allowedForced, allowedPolicy, 1001, covered)) { "the mark also beats the composer mode under an ALLOW policy ($mode)" }
            check(!ToolConsent.permits(allowedForced, allowedPolicy, 1002) { false }) { "a revoked mark stops the run in mode $mode" }
            val clientForced = mcpRun(client, mode = mode)
            ToolConsent.admit(clientForced, policy, 1000, covered)
            check(clientForced.state == "WAITING_APPROVAL" && !clientForced.standingApproval) { "a client is never covered by the mark in mode $mode" }
        }

        // Auto-approve allowed actions covers ASK calls, except camera and microphone built-ins, which need their own mark.
        val sensitiveStub: (ToolRun) -> Boolean = { it.arguments["tool"] in setOf("camera_capture", "microphone_transcribe", "microphone_level") }
        val allowed = ToolPolicy(mapOf("mcp.call" to Decision.ASK))
        fun autoRun(tool: String, server: String = "builtin") = mcpRun(master, tool = tool, mode = "auto_allowed", server = server)

        val cameraUnmarked = autoRun("camera_capture")
        ToolConsent.admit(cameraUnmarked, allowed, 1000, { false }, sensitiveStub)
        check(cameraUnmarked.state == "WAITING_APPROVAL" && !cameraUnmarked.standingApproval && !ToolConsent.permits(cameraUnmarked, allowed, 1001, { false })) {
            "auto_allowed does not pre-approve an unmarked camera_capture"
        }

        val cameraMarked = autoRun("camera_capture")
        ToolConsent.admit(cameraMarked, allowed, 1000, covered, sensitiveStub)
        check(cameraMarked.state == "WAITING_APPROVAL" && !cameraMarked.standingApproval && !ToolConsent.permits(cameraMarked, allowed, 1001, covered, sensitiveStub)) {
            "a stored mark never lets a sensitive camera_capture run without a prompt"
        }
        for (mode in listOf("policy", "ask", "auto_read", "auto_allowed")) for (decision in listOf(Decision.ASK, Decision.ALLOW)) {
            val sensitiveRun = mcpRun(master, tool = "microphone_level", mode = mode)
            ToolConsent.admit(sensitiveRun, ToolPolicy(mapOf("mcp.call" to decision)), 1000, { true }, sensitiveStub)
            check(sensitiveRun.state == "WAITING_APPROVAL" && !sensitiveRun.standingApproval) { "a sensitive call always prompts (mode $mode, $decision)" }
            check(!ToolConsent.permits(sensitiveRun, ToolPolicy(mapOf("mcp.call" to Decision.ALLOW)), 1001, { true }, sensitiveStub)) { "an unapproved sensitive run is not permitted (mode $mode, $decision)" }
        }
        val approvedSensitive = mcpRun(master, tool = "camera_capture", mode = "policy")
        val askPolicy = ToolPolicy(mapOf("mcp.call" to Decision.ASK))
        ToolConsent.admit(approvedSensitive, askPolicy, 1000, { true }, sensitiveStub)
        ToolConsent.approve(approvedSensitive, askPolicy, 1000)
        check(ToolConsent.permits(approvedSensitive, askPolicy, 1001, { true }, sensitiveStub)) { "the master's approval of that very call lets it run" }
        val standingSensitive = mcpRun(master, tool = "camera_capture"); standingSensitive.standingApproval = true
        check(!ToolConsent.permits(standingSensitive, askPolicy, 1001, { true }, sensitiveStub)) { "a standing approval never permits a sensitive run" }

        val sensors = autoRun("sensors_read")
        ToolConsent.admit(sensors, allowed, 1000, { false }, sensitiveStub)
        check(sensors.state == "QUEUED" && ToolConsent.permits(sensors, allowed, 1001, { false })) { "auto_allowed runs sensors_read by mode" }

        val external = autoRun("search", server = "docs")
        ToolConsent.admit(external, allowed, 1000, { false }, sensitiveStub)
        check(external.state == "QUEUED" && ToolConsent.permits(external, allowed, 1001, { false })) { "auto_allowed runs an external server tool by mode" }

        val askMarked = mcpRun(master, tool = "camera_capture", mode = "ask")
        ToolConsent.admit(askMarked, allowed, 1000, covered, sensitiveStub)
        check(askMarked.state == "WAITING_APPROVAL" && !askMarked.standingApproval) { "ask mode still prompts for a marked camera_capture" }
        val askUnmarkedCamera = mcpRun(master, tool = "camera_capture", mode = "ask")
        ToolConsent.admit(askUnmarkedCamera, allowed, 1000, { false }, sensitiveStub)
        check(askUnmarkedCamera.state == "WAITING_APPROVAL") { "ask mode prompts for an unmarked camera_capture" }

        val denied = ToolPolicy(mapOf("mcp.call" to Decision.DENY))
        check(runCatching { ToolConsent.admit(mcpRun(master), denied, 1000, covered) }.exceptionOrNull() is ToolDenied) { "a master DENY blocks even a marked tool" }

        // Revocation after admission: a queued run that loses its mark is not permitted to execute.
        val revoked = mcpRun(master)
        ToolConsent.admit(revoked, policy, 1000, covered)
        check(!ToolConsent.permits(revoked, policy, 1002) { false }) { "without the mark the queued run stops" }
        check(ToolConsent.permits(revoked, policy, 1003, covered)) { "with the mark it stays permitted" }

        // Approvals are bound to one run: a marked run's approval never covers a different call.
        val other = mcpRun(master, tool = "microphone_level")
        check(policy.decide(other.request, marked.approval, now = 1004) == Decision.ASK) { "an approval for one call does not cover another" }
    }

    val root = File("build/mcp-auto-approve-tests").apply { deleteRecursively(); mkdirs() }
    val secrets = mutableMapOf<String, String>()
    val vault = object : SecretVault {
        override fun read(slot: String) = secrets[slot]
        override fun save(slot: String, secret: String) { if (secret.isBlank()) secrets.remove(slot) else secrets[slot] = secret }
    }
    // A registry written before the fields existed reads them as off.
    File(root, "servers.json").writeText("""[{"id":"s1","name":"docs","url":"https://example.org/mcp","enabled":true,"disabledTools":[],"hasToken":false,"allowUnencrypted":false}]""")
    File(root, "builtin.json").writeText("""{"enabled":true,"disabledTools":[],"services":[]}""")
    val servers = McpServers(root, vault, { 0L }) { _, _, _ -> error("no connection in this check") }
    val legacy = servers.list().single()
    check(!legacy.autoApprove && legacy.autoApproveTools.isEmpty()) { "legacy records read as off" }
    val builtinLegacy = servers.all().first { it.id == BuiltinTools.SERVER_ID }
    check(!builtinLegacy.autoApprove && builtinLegacy.autoApproveTools.isEmpty()) { "a legacy builtin.json reads as off" }
    check(!servers.autoApproves("docs", "search")) { "legacy servers never auto-approve" }

    servers.setToolAutoApprove("s1", "search", true)
    check(servers.autoApproves("docs", "search") && !servers.autoApproves("docs", "fetch")) { "one tool is marked, the others are not" }
    val reopened = McpServers(root, vault, { 0L }) { _, _, _ -> error("no connection in this check") }
    check(reopened.list().single().autoApproveTools == setOf("search")) { "the per-tool mark survives a restart" }
    check(JsonParser.parseString(File(root, "servers.json").readText()).asJsonArray[0].asJsonObject.get("autoApproveTools").asJsonArray.size() == 1) { "the mark is stored in servers.json" }

    reopened.update("s1", null, null, null, autoApprove = true)
    check(reopened.autoApproves("docs", "fetch")) { "run-without-asking on the server covers every tool" }
    reopened.update("s1", null, setOf("search"), null)
    check(!reopened.autoApproves("docs", "search")) { "a disabled tool stays disabled, marked or not" }
    reopened.update("s1", false, null, null)
    check(!reopened.autoApproves("docs", "fetch")) { "a disabled server never auto-approves" }
    reopened.update("s1", true, emptySet(), null, autoApprove = false)
    check(!reopened.autoApproves("docs", "fetch")) { "clearing the server mark turns it off" }

    for (bad in listOf("resource:read", "prompt:get", "bad name!", "")) {
        check(runCatching { reopened.setToolAutoApprove("s1", bad, true) }.exceptionOrNull() is IllegalArgumentException) { "rejects tool name '$bad'" }
    }

    // Built-in tools: marks persist in builtin.json; sensitive camera and microphone tools are named for the confirmation.
    reopened.setToolAutoApprove(BuiltinTools.SERVER_ID, "sensors_read", true)
    check(reopened.autoApproves(BuiltinTools.SERVER_NAME, "sensors_read")) { "a harmless built-in tool is marked by its name" }
    for (tool in listOf("camera_capture", "contacts_search", "location_last_known", "calendar_events", "sms_draft")) {
        check(runCatching { reopened.setToolAutoApprove(BuiltinTools.SERVER_ID, tool, true) }.exceptionOrNull() is IllegalArgumentException) { "$tool cannot be marked" }
    }
    // Marks saved before these tools became sensitive, and the server-wide switch, are ignored for them without a crash.
    File(root, "builtin.json").writeText("""{"enabled":true,"disabledTools":[],"services":[],"autoApprove":true,"autoApproveTools":["camera_capture","alarm_set","sensors_read"]}""")
    val stale = McpServers(root, vault, { 0L }) { _, _, _ -> error("no connection in this check") }
    check(!stale.autoApproves(BuiltinTools.SERVER_NAME, "camera_capture") && !stale.autoApproves(BuiltinTools.SERVER_ID, "alarm_set")) { "stored marks and the server switch never cover sensitive tools" }
    check(stale.autoApproves(BuiltinTools.SERVER_NAME, "sensors_read") && stale.autoApproves(BuiltinTools.SERVER_NAME, "calc")) { "the server switch still covers harmless tools" }
    val staleListing = JsonParser.parseString(McpAdminRoutes(stale).handle("GET", "/api/admin/mcp", ByteArray(0))!!.body).asJsonObject.getAsJsonArray("servers")
        .map { it.asJsonObject }.first { it.get("id").asString == BuiltinTools.SERVER_ID }.getAsJsonArray("autoApproveTools").map { it.asString }
    check(staleListing == listOf("sensors_read")) { "the listing hides stale marks of sensitive tools: $staleListing" }
    File(root, "builtin.json").writeText("""{"enabled":true,"disabledTools":[],"services":[],"autoApproveTools":["sensors_read"]}""")
    val rebuilt = McpServers(root, vault, { 0L }) { _, _, _ -> error("no connection in this check") }
    check(rebuilt.all().first { it.id == BuiltinTools.SERVER_ID }.autoApproveTools == setOf("sensors_read")) { "built-in marks persist in builtin.json" }
    check(rebuilt.sensitiveTools().containsAll(listOf("calendar_events", "contacts_search", "location_last_known"))) { "private reads are sensitive" }
    check(!rebuilt.sensitiveTools().any { it in setOf("network_status", "sensors_read", "calc", "utc_time", "word_count", "device_status") }) { "harmless tools are not sensitive" }
    check(rebuilt.sensitiveTools().containsAll(listOf("camera_capture", "microphone_transcribe", "microphone_level"))) { "camera and microphone tools need confirmation" }
    check(rebuilt.sensitiveTools().containsAll(listOf("calendar_add_event", "alarm_set", "timer_set", "alarm_dismiss", "sms_draft"))) { "calendar writes, alarms, timers and message drafts need confirmation" }
    check(rebuilt.isSensitive(BuiltinTools.SERVER_ID, "timer_set") && rebuilt.isSensitive(BuiltinTools.SERVER_NAME, "calendar_add_event")) { "the sensitive predicate covers calendar writes and alarms" }
    check(!rebuilt.sensitiveTools().contains("web_search")) { "other built-in tools need none" }
    check(rebuilt.isSensitive(BuiltinTools.SERVER_ID, "camera_capture") && rebuilt.isSensitive(BuiltinTools.SERVER_NAME, "microphone_level")) { "the sensitive predicate covers built-in camera and microphone" }
    check(!rebuilt.isSensitive(BuiltinTools.SERVER_ID, "sensors_read") && !rebuilt.isSensitive("docs", "camera_capture")) { "a sensor tool or an external server is never sensitive" }
    val sensitiveCall = McpCallTool(rebuilt)
    check(sensitiveCall.isSensitive(mapOf("server" to BuiltinTools.SERVER_ID, "tool" to "camera_capture")) && !sensitiveCall.isSensitive(mapOf("server" to "docs", "tool" to "search"))) { "mcp.call reports sensitivity from the same predicate" }

    // Admin replies: the flags appear in the listing; a bad body is refused; the admin route has the master-only gate.
    val admin = McpAdminRoutes(rebuilt)
    val put = admin.handle("PUT", "/api/admin/mcp/builtin/tools/network_status", """{"autoApprove":true}""".toByteArray())!!
    check(put.status == 200 && put.body.contains("\"autoApproveTools\"") && put.body.contains("network_status")) { "the admin route marks one harmless built-in tool" }
    check(admin.handle("PUT", "/api/admin/mcp/builtin/tools/microphone_level", """{"autoApprove":true}""".toByteArray())!!.status == 400) { "the admin route refuses to mark a sensitive tool" }
    check(admin.handle("PUT", "/api/admin/mcp/builtin/tools/microphone_level", """{"autoApprove":false}""".toByteArray())!!.status == 200) { "clearing a sensitive tool's mark is always allowed" }
    check(admin.handle("PUT", "/api/admin/mcp/builtin/tools/network_status", """{"autoApprove":"yes"}""".toByteArray())!!.status == 400) { "autoApprove must be a boolean" }
    check(admin.handle("PUT", "/api/admin/mcp/builtin/tools/resource:read", """{"autoApprove":true}""".toByteArray())!!.status == 400) { "reserved names are refused" }
    check(admin.handle("PUT", "/api/admin/mcp/not-a-uuid/tools/search", """{"autoApprove":true}""".toByteArray())!!.status == 400) { "the server id must be a UUID" }
    val listing = admin.handle("GET", "/api/admin/mcp", ByteArray(0))!!.body
    check(listing.contains("\"sensitiveTools\"") && listing.contains("\"autoApprove\"")) { "the listing carries the flags" }
    // Server-level switch through the route, builtin and custom: PUT then GET shows it, and it survives a rebuild.
    val uuid = "0b1f6f0e-5c1a-4a58-9d0e-3b7a1d2c4e5f"
    val switchRoot = File(root, "switch").also { it.mkdirs() }
    File(switchRoot, "servers.json").writeText("""[{"id":"$uuid","name":"deepwiki","url":"https://example.org/mcp","enabled":false,"disabledTools":[],"hasToken":false,"allowUnencrypted":false}]""")
    val switchAdmin = McpAdminRoutes(McpServers(switchRoot, vault, { 0L }) { _, _, _ -> error("no connection in this check") })
    for (id in listOf(BuiltinTools.SERVER_ID, uuid)) {
        check(switchAdmin.handle("PUT", "/api/admin/mcp/$id", """{"autoApprove":true}""".toByteArray())!!.status == 200) { "server switch accepted for $id" }
        val seen = JsonParser.parseString(switchAdmin.handle("GET", "/api/admin/mcp", ByteArray(0))!!.body).asJsonObject.getAsJsonArray("servers").map { it.asJsonObject }.first { it.get("id").asString == id }
        check(seen.get("autoApprove").asBoolean) { "the listing shows the server switch on for $id" }
    }
    check(File(switchRoot, "servers.json").readText().contains("\"autoApprove\":true") && File(switchRoot, "builtin.json").readText().contains("\"autoApprove\":true")) { "both server switches are written to disk" }
    check(!Access.mayAdminister(client, Channel.NATIVE)) { "a client identity is not an administrator: AdminRoutes refuses it" }

    println("MCP auto-approve checks passed: master-only decision, ASK-only, explicit mode precedence, DENY, revocation, per-run approval scope, auto-approve mode vs camera/microphone tools, legacy files read off, persistence, validation, admin replies")
}
