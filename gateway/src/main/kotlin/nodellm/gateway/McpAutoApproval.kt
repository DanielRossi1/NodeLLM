package nodellm.gateway

/**
 * Master settings that let an MCP call run without a prompt: per server ("Run without asking") and per tool. Only the master
 * writes them, and only the stored settings count: tool descriptions and annotations sent by a server never do.
 */
interface AutoApprovable {
    /** Whether the master's stored settings cover this call's server and tool. The caller still applies the policy and the phone-master check. */
    fun autoApproves(arguments: Map<String, String>): Boolean
    /**
     * Whether this call acts on the phone or reaches private data through a built-in tool (see [McpAutoApproval.SENSITIVE_SERVICES]).
     * Such a call always creates an approval prompt: no stored mark, composer mode or policy ALLOW pre-approves it.
     */
    fun isSensitive(arguments: Map<String, String>): Boolean = false
}

internal object McpAutoApproval {
    const val MAXIMUM_TOOLS = 256
    private val TOOL_NAME = Regex("[A-Za-z0-9_.-]{1,64}")
    /**
     * Built-in services that act on the phone (camera, microphone, text drafts, calendar writes, alarms and timers) or read private
     * data (calendar events, contacts, last known location). Their calls ALWAYS ask the master: "Run without asking", "Always allow"
     * and "Auto-approve allowed actions" never cover them. Network status and sensor readings stay outside: they carry no personal
     * content and have no effect on the phone.
     */
    val SENSITIVE_SERVICES = setOf(
        BuiltinService.CAMERA, BuiltinService.MICROPHONE, BuiltinService.SMS, BuiltinService.CALENDAR_WRITE, BuiltinService.ALARMS,
        BuiltinService.CALENDAR, BuiltinService.CONTACTS, BuiltinService.LOCATION)

    /** A tool name the master can mark. Reserved pseudo-tools (resource:read, prompt:get) are never marked by name. */
    fun requireToolName(name: String) {
        require(TOOL_NAME.matches(name) && !McpReads.isReserved(name)) { "Tool name is not valid for run-without-asking" }
    }

    fun validated(names: Set<String>): Set<String> {
        require(names.size <= MAXIMUM_TOOLS) { "At most $MAXIMUM_TOOLS tools can run without asking" }
        names.forEach(::requireToolName)
        return names
    }
}
