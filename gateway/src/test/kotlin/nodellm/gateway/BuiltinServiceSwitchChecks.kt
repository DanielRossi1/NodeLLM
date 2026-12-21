package nodellm.gateway

import com.google.gson.JsonObject
import java.io.File
import java.nio.file.Files
import nodellm.core.*

private val user = Identity("user-1", "client-1", Role.USER, Scopes.user)

private fun registry(directory: File?, services: FakeServices) =
    McpServers(directory, McpMemoryVault(), { 0L }, services.tools { 0L }) { _, _, _ -> error("no external server in this check") }

/** Host check: the owner's service switches: default OFF, ON only with the permission, refusal and revocation, persistence, and what the model sees. */
fun main() {
    val directory = Files.createTempDirectory("builtin-service-switches").toFile()
    val services = FakeServices()
    val servers = registry(directory, services)

    // Default: every switch is OFF, nothing is in builtin.json, and no tool is offered.
    check(servers.builtinServices().map { it.enabled }.all { !it }) { "every service is off by default" }
    check(!File(directory, "builtin.json").exists() || !File(directory, "builtin.json").readText().contains("calendar")) { "defaults store no switch" }
    check(McpFindTool(servers).execute(user, mapOf("query" to "calendar")) { false }.output.let { !it.contains("calendar_events") && !it.contains("agenda") }) { "off services are not searchable" }
    check(servers.call("Built-in tools", "calendar_events", JsonObject()) == (BuiltinService.CALENDAR.offText to true)) { "a direct call to an off service says so" }
    check(services.calendar.windows.isEmpty()) { "an off service never reads" }

    // ON without the permission: nothing changes and the caller must ask Android.
    check(servers.setBuiltinService(BuiltinService.CALENDAR, true) == SwitchChange.PERMISSION_NEEDED) { "ON asks for the permission first" }
    check(servers.builtinServices().single { it.service == BuiltinService.CALENDAR }.enabled.not()) { "the switch stays OFF without the permission" }

    // Android grants it: the switch turns ON and the tool is offered; mcp.tools now lists it.
    services.permissions.granted += BuiltinService.CALENDAR
    check(servers.setBuiltinService(BuiltinService.CALENDAR, true) == SwitchChange.CHANGED) { "ON with the permission changes the switch" }
    val found = McpFindTool(servers).execute(user, mapOf("query" to "calendar")) { false }.output
    check(found.contains("tool calendar_events")) { "an ON service is searchable" }
    check(servers.builtinServices().single { it.service == BuiltinService.CALENDAR }.let { it.enabled && it.permissionGranted && !it.requestDenied }) { "granted and on" }
    check(File(directory, "builtin.json").readText().contains("\"services\":[\"calendar\"]")) { "the switch is saved in builtin.json" }
    check(servers.builtinServices().single { it.service == BuiltinService.CONTACTS }.enabled.not()) { "other services stay off" }

    // Persistence: a new registry on the same folder reads the switch back.
    check(registry(directory, services).builtinServices().single { it.service == BuiltinService.CALENDAR }.enabled) { "the switch survives a restart" }

    // Revoked in system settings: the switch stays ON, the page says not granted, and a read answers without crashing.
    services.permissions.granted -= BuiltinService.CALENDAR
    services.calendar.denied = true
    check(servers.builtinServices().single { it.service == BuiltinService.CALENDAR }.let { it.enabled && !it.permissionGranted }) { "revoked shows not granted" }
    check(servers.call("Built-in tools", "calendar_events", JsonObject()) == ("Android permission not granted." to true)) { "a revoked permission answers, not crashes" }
    services.calendar.denied = false

    // A request Android refused: the switch stays OFF and the refusal is shown until the next try.
    check(servers.setBuiltinService(BuiltinService.LOCATION, true) == SwitchChange.PERMISSION_NEEDED) { "location needs the permission" }
    servers.completeBuiltinServiceRequest(BuiltinService.LOCATION)
    check(servers.builtinServices().single { it.service == BuiltinService.LOCATION }.let { !it.enabled && it.requestDenied }) { "a refused request reverts to OFF with a message" }
    check(servers.setBuiltinService(BuiltinService.LOCATION, false) == SwitchChange.CHANGED && servers.builtinServices().single { it.service == BuiltinService.LOCATION }.requestDenied.not()) { "switching OFF clears the message" }

    // A request Android granted: ON, no message.
    services.permissions.granted += BuiltinService.LOCATION
    servers.completeBuiltinServiceRequest(BuiltinService.LOCATION)
    check(servers.builtinServices().single { it.service == BuiltinService.LOCATION }.let { it.enabled && !it.requestDenied }) { "a granted request turns ON" }

    // Turning the built-in server off or changing its tools keeps the service switches.
    servers.update(BuiltinTools.SERVER_ID, false, setOf("utc_time"), null)
    val reopened = registry(directory, services)
    check(reopened.builtinServices().single { it.service == BuiltinService.LOCATION }.enabled && !reopened.all().single().enabled) { "server settings keep the switches" }
    check(reopened.builtinServices().single { it.service == BuiltinService.CALENDAR }.enabled) { "the calendar switch survives the record change" }
    servers.update(BuiltinTools.SERVER_ID, true, emptySet(), null)

    // The file: unknown wire names and a missing key are read as nothing on.
    File(directory, "builtin.json").writeText("""{"enabled":true,"disabledTools":[],"services":["contacts","fax"]}""")
    check(registry(directory, services).builtinServices().filter { it.enabled }.map { it.service } == listOf(BuiltinService.CONTACTS)) { "unknown names are ignored" }
    File(directory, "builtin.json").writeText("""{"enabled":true,"disabledTools":[]}""")
    check(registry(directory, services).builtinServices().none { it.enabled }) { "a file without services has no switch on" }

    // The model never sees an OFF service: its tools are neither listed nor searchable.
    val offRegistry = registry(null, FakeServices(permissions = FakePermissions(*BuiltinService.entries.toTypedArray())))
    check(offRegistry.discover().tools.none { it.second.name in setOf("calendar_events", "contacts_search", "location_last_known", "network_status") }) { "discovery hides OFF services" }
    check(offRegistry.discover().tools.size == 4) { "only the four base tools are discovered with every switch off" }
    println("Built-in service switch checks passed: default OFF, permission before ON, revocation, refusal message, persistence, unknown names, and OFF services hidden from discovery and mcp.tools")
}
