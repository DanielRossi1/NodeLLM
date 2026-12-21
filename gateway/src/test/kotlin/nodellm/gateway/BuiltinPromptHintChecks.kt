package nodellm.gateway

import java.nio.file.Files
import nodellm.core.*

/**
 * The built-in tools the prompt may name come from the owner's live settings: the server switch, disabled tools and the
 * service switches. An off service or a disabled tool is never listed; mcp.call says the server needs no search.
 */
fun main() {
    fun hints(servers: McpServers) = servers.builtinHints().associate { it.name to it.arguments }
    val directory = Files.createTempDirectory("builtin-prompt-hints").toFile()
    val services = FakeServices()
    val servers = McpServers(directory, McpMemoryVault(), { 0L }, services.tools { 0L }) { _, _, _ -> error("no external server in this check") }

    check(hints(servers) == mapOf("calc" to listOf("expression"), "utc_time" to emptyList(), "word_count" to listOf("text"),
        "device_status" to emptyList())) { "the four local tools with their argument names: ${hints(servers)}" }

    // An ON service is named with its arguments; an OFF one is not.
    services.permissions.granted += BuiltinService.CALENDAR
    check("calendar_events" !in hints(servers)) { "an OFF service is never named" }
    check(servers.setBuiltinService(BuiltinService.CALENDAR, true) == SwitchChange.CHANGED) { "the calendar switch turns on" }
    check(hints(servers)["calendar_events"] == listOf("days?")) { "an ON service is named with its schema arguments: ${hints(servers)}" }

    // Optional arguments carry the mark, so a model does not fill them by default (alarm_set once received "days": [0] for a one-time alarm).
    services.permissions.granted += BuiltinService.ALARMS
    check(servers.setBuiltinService(BuiltinService.ALARMS, true) == SwitchChange.CHANGED) { "the alarms switch turns on" }
    check(hints(servers)["alarm_set"] == listOf("hour", "minute", "label?", "days?") && hints(servers)["timer_set"] == listOf("seconds", "label?")) { "optional marks: ${hints(servers)}" }
    servers.setBuiltinService(BuiltinService.ALARMS, false)

    // A disabled tool drops out; the whole server off names nothing.
    servers.update(BuiltinTools.SERVER_ID, enabled = null, disabledTools = setOf("calc"), token = null)
    check("calc" !in hints(servers) && "utc_time" in hints(servers)) { "a disabled tool is not named" }
    servers.update(BuiltinTools.SERVER_ID, enabled = false, disabledTools = null, token = null)
    check(servers.builtinHints().isEmpty()) { "a disabled built-in server names no tool" }
    servers.update(BuiltinTools.SERVER_ID, enabled = true, disabledTools = emptySet(), token = null)
    check(hints(servers).size == 5 && "calc" in hints(servers)) { "re-enabling restores the enabled tools" }

    // mcp.call tells the model the built-in server needs no search.
    val description = McpCallTool(servers).schema.description
    check(description.contains("server \"builtin\" needs no search")) { "mcp.call says builtin needs no search" }
    check(McpFindTool(servers).schema.description.contains("Call it before mcp.call")) { "mcp.tools keeps its own instruction" }
    println("Built-in prompt hint checks passed: names and arguments come from the live switches, off services and disabled tools are never named, mcp.call names builtin")
}
