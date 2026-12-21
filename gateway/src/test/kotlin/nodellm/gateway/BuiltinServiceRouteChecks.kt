package nodellm.gateway

import nodellm.core.*

/** A phone control that records the permission requests the admin route makes; the answer comes later, from the Activity. */
private class PermissionControl(private val servers: McpServers, private val busy: Boolean = false) : NodeControl {
    val requested = mutableListOf<BuiltinService>()
    override val mcpServers: McpServers get() = servers
    override fun snapshot() = mapOf("model" to "fixture")
    override fun configureEngine(contextSize: Int, threads: Int) {}
    override fun setSystemPrompt(prompt: String) {}
    override fun setPort(port: Int) {}
    override fun setSearchKey(secret: String) {}
    override fun pickModel() {}
    override fun reloadModel() {}
    override fun requestServicePermission(service: BuiltinService) {
        if (busy) throw NodeBusy("Open NodeLLM on the phone to allow ${service.label}.")
        requested += service
    }
}

private fun bodyOf(json: String) = json.toByteArray()

/** Host check: the service switch route is master-only and strict, asks for the permission before turning a switch on, and reports the state. */
fun main() {
    val permissions = FakePermissions()
    val services = FakeServices(permissions = permissions)
    val servers = McpServers(null, McpMemoryVault(), { 0L }, services.tools { 0L }) { _, _, _ -> error("no external server") }
    val control = PermissionControl(servers)
    val routes = McpAdminRoutes(servers) { control.requestServicePermission(it) }

    // Listing: the built-in server carries its ten switches, each with its permission state; external servers carry none.
    val listing = routes.handle("GET", "/api/admin/mcp", byteArrayOf())!!
    val built = com.google.gson.JsonParser.parseString(listing.body).asJsonObject.getAsJsonArray("servers").first().asJsonObject
    check(built.get("id").asString == BuiltinTools.SERVER_ID && built.getAsJsonArray("services").size() == 10) { "the built-in server lists ten services" }
    check(built.getAsJsonArray("services").all { !it.asJsonObject.get("enabled").asBoolean && !it.asJsonObject.get("permissionGranted").asBoolean }) { "defaults: off and not granted" }

    // ON without the permission: 202, the phone is asked, and the switch is still OFF.
    val asked = routes.handle("PUT", "/api/admin/mcp/builtin/services/calendar", bodyOf("""{"enabled":true}"""))!!
    check(asked.status == 202 && asked.body.contains("permission-requested") && control.requested == listOf(BuiltinService.CALENDAR)) { "ON asks the phone" }
    check(servers.builtinServices().single { it.service == BuiltinService.CALENDAR }.enabled.not()) { "the switch waits for Android" }

    // The permission is granted: the same ON is a plain 200 and nothing is asked again.
    permissions.granted += BuiltinService.CALENDAR
    val on = routes.handle("PUT", "/api/admin/mcp/builtin/services/calendar", bodyOf("""{"enabled":true}"""))!!
    check(on.status == 200 && control.requested.size == 1 && on.body.contains("\"enabled\":true")) { "granted ON is saved without a prompt" }
    check(routes.handle("PUT", "/api/admin/mcp/builtin/services/calendar", bodyOf("""{"enabled":false}"""))!!.status == 200) { "OFF always saves" }

    // The Activity answers: a refusal keeps the switch OFF with the message in the listing.
    servers.completeBuiltinServiceRequest(BuiltinService.LOCATION)
    val refused = com.google.gson.JsonParser.parseString(routes.handle("GET", "/api/admin/mcp", byteArrayOf())!!.body).asJsonObject
        .getAsJsonArray("servers").first().asJsonObject.getAsJsonArray("services").single { it.asJsonObject.get("id").asString == "location" }.asJsonObject
    check(!refused.get("enabled").asBoolean && refused.get("requestDenied").asBoolean) { "a refused request is shown" }

    // Strict input and unknown names: 404 for a name, 400 for anything but a boolean "enabled".
    check(routes.handle("PUT", "/api/admin/mcp/builtin/services/fax", bodyOf("""{"enabled":true}"""))!!.status == 404) { "unknown service is 404" }
    check(routes.handle("PUT", "/api/admin/mcp/builtin/services/calendar", bodyOf("""{"enabled":"yes"}"""))!!.status == 400) { "enabled must be a boolean" }
    check(routes.handle("PUT", "/api/admin/mcp/builtin/services/calendar", bodyOf("""{}"""))!!.status == 400) { "enabled is required" }
    check(routes.handle("PUT", "/api/admin/mcp/builtin/services/calendar", bodyOf("""{"enabled":true,"token":"x"}"""))!!.status == 400) { "other fields are refused" }
    check(control.requested.size == 1) { "refused input never reaches the phone" }

    // No phone to show the prompt: 409 and nothing changes.
    val absent = McpAdminRoutes(servers) { PermissionControl(servers, busy = true).requestServicePermission(it) }
    val noPhone = absent.handle("PUT", "/api/admin/mcp/builtin/services/network", bodyOf("""{"enabled":true}"""))!!
    check(noPhone.status == 409 && noPhone.body.contains("NODE_BUSY")) { "no activity is a busy node, not a 502" }
    check(servers.builtinServices().single { it.service == BuiltinService.NETWORK }.enabled.not()) { "no prompt, no change" }

    // Hosts without a phone refuse the request with the unsupported message rather than succeeding.
    check(McpAdminRoutes(servers).handle("PUT", "/api/admin/mcp/builtin/services/contacts", bodyOf("""{"enabled":true}"""))!!.status == 409) { "hosts cannot prompt" }

    // Master only: a client, even with a valid key, never reaches the switch.
    val keys = KeyRegistry(); val queue = QueuePolicy(keys::priority); val master = Identity("master", "native-master", Role.MASTER, Scopes.user)
    JobEngine(PriorityScheduler(queue), null).use { engine ->
        val gateway = Gateway(keys, engine, admin = AdminRoutes(keys, engine, queue, ToolPolicy(), control), limiter = RequestRateLimiter.unlimited())
        val issued = gateway.nativeDispatch(master, "POST", "/api/admin/clients", "application/json",
            """{"userId":"lan-client","priority":"HIGH","maximumTokens":256,"dailyTokenLimit":1000,"expiresAt":0}""".toByteArray())
        check(issued.status == 201) { issued.body }
        val issuedKey = com.google.gson.JsonParser.parseString(issued.body).asJsonObject["secret"].asString
        val before = control.requested.size
        check(gateway.dispatch("PUT", "/api/admin/mcp/builtin/services/calendar", "Bearer $issuedKey", "application/json", bodyOf("""{"enabled":true}""")).status == 403) { "a client is refused" }
        check(gateway.dispatch("PUT", "/api/admin/mcp/builtin/services/calendar", null, "application/json", bodyOf("""{"enabled":true}""")).status in setOf(401, 403)) { "no key is refused" }
        check(control.requested.size == before) { "clients never reach the permission prompt" }
        check(gateway.nativeDispatch(master, "PUT", "/api/admin/mcp/builtin/services/calendar", "application/json", bodyOf("""{"enabled":false}""")).status == 200) { "the phone master can switch a service" }
    }
    println("Built-in service route checks passed: master-only switch route, prompt before ON, strict bodies, unknown names 404, busy phone 409, and the listing with per-service permission state")
}
