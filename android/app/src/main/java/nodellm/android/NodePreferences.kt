package nodellm.android

import android.content.SharedPreferences
import nodellm.core.Decision
import nodellm.core.PriorityLevel

/** Persisted master policy; migrates the pre-level "priority-endpoint/client" integer entries. */
object NodePreferences {
    fun migratePort(preferences: SharedPreferences) {
        if (preferences.getInt("port-schema", 0) >= 2) return
        val previous = if (preferences.contains("port")) preferences.getInt("port", 0) else null
        val port = nodellm.core.ServerPorts.migrate(previous, preferences.getBoolean("port-custom", false))
        check(preferences.edit().putInt("port", port).putInt("port-schema", 2).commit()) { "Could not save the service port" }
    }
    private const val LEVEL = "priority-level:"
    private const val LEGACY_ENDPOINT = "priority-endpoint:"
    private const val LEGACY_CLIENT = "priority-client:" // Key settings are now the only source.
    private const val TOOL = "tool-rule:"

    fun endpointLevels(preferences: SharedPreferences): Map<String, PriorityLevel> {
        val all = preferences.all
        val legacy = all.filterKeys { it.startsWith(LEGACY_ENDPOINT) }
            .mapNotNull { (key, value) -> (value as? Int)?.let { key.removePrefix(LEGACY_ENDPOINT) to PriorityLevel.legacyEndpoint(it) } }
        val current = all.filterKeys { it.startsWith(LEVEL) }
            .mapNotNull { (key, value) -> runCatching { key.removePrefix(LEVEL) to PriorityLevel.named(value as String) }.getOrNull() }
        val levels = (legacy + current).toMap()
        if (all.keys.any { it.startsWith(LEGACY_ENDPOINT) || it.startsWith(LEGACY_CLIENT) }) {
            val edit = preferences.edit()
            all.keys.filter { it.startsWith(LEGACY_ENDPOINT) || it.startsWith(LEGACY_CLIENT) }.forEach { edit.remove(it) }
            levels.forEach { (endpoint, level) -> edit.putString(LEVEL + endpoint, level.name) }
            // The migrated levels are already in memory; a failed write is retried at the next start.
            if (!edit.commit()) android.util.Log.w("NodeLLM", "Priority migration not persisted")
        }
        return levels
    }

    fun saveEndpointLevels(preferences: SharedPreferences, levels: Map<String, PriorityLevel>): Boolean {
        val edit = preferences.edit()
        levels.forEach { (endpoint, level) -> edit.putString(LEVEL + endpoint, level.name) }
        return edit.commit()
    }

    fun toolRules(preferences: SharedPreferences): Map<String, Decision> = preferences.all.filterKeys { it.startsWith(TOOL) }
        .mapNotNull { (key, value) -> runCatching { key.removePrefix(TOOL) to Decision.valueOf(value as String) }.getOrNull() }.toMap()

    private const val MCP_DISCOVERY_MIGRATED = "migration:mcp-tools-ask"

    /**
     * The master could not change mcp.tools, so a saved ALLOW was only the old default written with other rules.
     * Dropping it once lets the current default apply; choices saved later are kept.
     */
    fun migrateMcpDiscovery(preferences: SharedPreferences, tool: String): Boolean {
        if (preferences.getBoolean(MCP_DISCOVERY_MIGRATED, false)) return true
        val edit = preferences.edit()
        if (preferences.getString(TOOL + tool, null) == Decision.ALLOW.name) edit.remove(TOOL + tool)
        return edit.putBoolean(MCP_DISCOVERY_MIGRATED, true).commit()
    }

    /** Image engine device: "cpu" (default) or "gpu" (OpenCL only after the on-device self-test passes). */
    fun diffusionDevice(preferences: SharedPreferences): String =
        preferences.getString("diffusion-device", "cpu")?.takeIf { it in setOf("cpu", "gpu") } ?: "cpu"

    fun saveDiffusionDevice(preferences: SharedPreferences, device: String): Boolean {
        require(device in setOf("cpu", "gpu")) { "Unknown diffusion device" }
        return preferences.edit().putString("diffusion-device", device).commit()
    }

    fun saveToolRules(preferences: SharedPreferences, rules: Map<String, Decision>): Boolean {
        val edit = preferences.edit()
        rules.forEach { (tool, decision) -> edit.putString(TOOL + tool, decision.name) }
        return edit.commit()
    }
}
